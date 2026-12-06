"""Run with python -B -m unittest discover -s scripts/device-test/tests."""

import importlib.util
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("drive_summary", Path(__file__).parents[1] / "summarize-drive-traces.py")
drive = importlib.util.module_from_spec(spec)
spec.loader.exec_module(drive)
T = drive.utc("2026-11-28T14:00:00Z")
S = drive.SECOND


class DriveSummaryTest(unittest.TestCase):
    def test_combined_summary_reads_an_in_app_event_window(self):
        report = {"schema": drive.EVENT_WINDOW_SCHEMA, "events": [
            {"atUtc": drive.stamp(T), "event": "projection-change", "details": "projection=Projection"},
            {"atUtc": drive.stamp(T + S), "event": "player-discontinuity"},
        ]}
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / "bookwave-window.json").write_text(json.dumps(report), encoding="utf-8")
            window, = drive.summarize(folder)["windows"]
            self.assertEqual("connect", window["phase"])
            self.assertIn({"ms": 1000.0, "event": "player-discontinuity"}, window["bookwave"])

    def test_extracts_first_and_last_minutes_from_event_times(self):
        doc = {
            "build": "123",
            "generatedAtUtc": "2026-11-30T00:00:00Z",
            "timeline": [
                {"atUtc": "2026-11-28T15:05:00+01:00", "event": "last"},
                {"atUtc": "2026-11-28T14:01:00Z", "event": "first-edge"},
                {"atUtc": "2026-11-28T14:00:00Z", "event": "first"},
                {"atUtc": "2026-11-28T14:01:00.000001Z", "event": "outside"},
                {"atUtc": "no timestamp", "event": "invalid"},
            ],
            "attempts": [{"attempt": 2, "events": [
                {"atUtc": "2026-11-28T14:04:00Z", "event": "last-edge", "details": "gapUs=140000"}
            ]}],
            "playbackTestSuite": {"runs": [{"runId": 3, "observations": [
                {"atUtc": "2026-11-28T14:04:10Z", "heard": "Skip"}
            ]}]},
            "current": {"note": "not an event"},
        }

        first = drive.event_window(doc, "first", 1)
        last = drive.event_window(doc, "last", 1)

        self.assertEqual(["first", "first-edge"], [row["event"] for row in first["events"]])
        self.assertEqual("2026-11-28T14:05:00+00:00", last["window"]["toUtc"])
        self.assertEqual(["last-edge", None, "last"], [row.get("event") for row in last["events"]])
        self.assertEqual("gapUs=140000", last["events"][0]["details"])
        self.assertEqual(2, last["events"][0]["attempt"])
        self.assertEqual(3, last["events"][1]["runId"])
        self.assertNotIn("current", last)

    def test_refuses_empty_event_windows_and_preserves_original_export(self):
        with self.assertRaisesRegex(ValueError, "timestamped"):
            drive.event_window({"generatedAtUtc": "2026-11-28T14:01:00Z"}, "first", 1)
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / "bookwave-diagnostics.json"
            doc = {"timeline": [{"atUtc": "2026-11-28T14:05:00Z", "event": "pause"}]}
            source.write_text(json.dumps(doc), encoding="utf-8")
            report = drive.event_window(doc, "first", 0.5)
            with self.assertRaises(ValueError):
                drive.save_report(report, source)
            self.assertEqual(doc, json.loads(source.read_text(encoding="utf-8")))

    def test_pause_evidence_is_selected_by_its_own_timestamp(self):
        doc = {"pauseReviews": [{"pausedAtUtc": "2026-11-28T14:01:10Z", "symptom": "Skip", "evidence": [
            "2026-11-28T14:00:05Z audio-write gapUs=120000",
            "2026-11-28T14:01:09Z audio-write gapUs=220000 zeroWrites=2",
        ]}]}
        first = drive.event_window(doc, "first", 1)
        last = drive.event_window(doc, "last", 1)
        self.assertEqual(["gapUs=120000"], [row["details"] for row in first["events"]])
        evidence, review = last["events"]
        self.assertEqual("gapUs=220000 zeroWrites=2", evidence["details"])
        self.assertEqual("Skip", review["symptom"])
        self.assertNotIn("evidence", review)

    def test_speaker_trial_and_checkpoint_source_survive_drive_cleanup(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            rows = [dict(atUtc=drive.stamp(T+i), event=kind, details=value)
                    for i, (kind, value) in enumerate([
                        ("car-bluetooth-window", ""), ("headset-output-test", "case=SpeakerProtection500"),
                        ("car-media-protection", "stage=Muted"), ("headset-checkpoint", "source=NativePresentation"),
                        ("headset-checkpoint", "source=private")])]
            (folder / "bookwave-drive.json").write_text(json.dumps({"attempts": [{"attempt": 1,
                "startedAtUtc": drive.stamp(T), "events": rows}]}))
            events, _, cases, *_ = drive.app_events(folder)
            self.assertIn("SpeakerProtection500", cases.values())
            self.assertEqual(["car-media-protection:Muted", "headset-checkpoint:NativePresentation"],
                             [label for _, label in events])

    def test_rejected_early_choice_is_not_the_effective_case_at_car_link(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            choice = dict(atUtc=drive.stamp(T-S), requestedCase="EarlyTakeBack1000", activeCase="EarlyTakeBack500",
                          action="apply", result="PauseFirst")
            timeline = [dict(atUtc=drive.stamp(T), event="car-bluetooth-window"),
                        dict(atUtc=drive.stamp(T), event="headset-output-test", details="case=EarlyTakeBack500"),
                        dict(atUtc=drive.stamp(T), event="headset-take-back", details="stage=Early outcome=NotPlayingAtCarLink"),
                        dict(atUtc=drive.stamp(T+S), event="output-focus-decision", details="outcome=Pause focusEvidence=Same")]
            doc = {"timeline": timeline, "playbackTestSuite": {"headsetOutputHistory": [choice]}}
            (folder / "bookwave-diagnostics-test.json").write_text(json.dumps(doc))
            report = drive.summarize(folder)
            self.assertEqual([choice], report["headsetOutputHistory"])
            self.assertEqual(["EarlyTakeBack500"], report["windows"][0]["cases"])
            events = {row["event"] for row in report["windows"][0]["bookwave"]}
            self.assertTrue({"early:NotPlayingAtCarLink", "focus:Pause:Same"} <= events)

    def test_combines_daily_and_manual_milestones_and_preserves_source_files(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            def e(at, event, details=""):
                return {"atUtc": drive.stamp(T+at), "event": event, "details": details}
            events = [e(0, "car-bluetooth-window"),
                      e(50_000, "headset-output-test", "case=EarlyTakeBack500"),
                      e(100_000, "headset-take-back", "stage=Early outcome=Transferable"),
                      e(120_000, "headset-take-back", "stage=Early outcome=Requested private=secret-fixture"),
                      e(S, "projection-change", "projection=Projection"),
                      e(8*S, "headset-take-back", "stage=Early outcome=TrackReturned"),
                      e(40*S, "projection-change", "projection=NotConnected")]
            doc = {"timeline": events, "attempts": [{"startedAtUtc": drive.stamp(T), "attempt": 2,
                    "endedAtUtc": drive.stamp(T+40*S), "endReason": "projection-disconnect", "events": events}],
                   "playbackTestSuite": {"runs": [{"runId": 4, "startUtc": drive.stamp(T-S),
                    "endUtc": drive.stamp(T+42*S), "headsetOutputAtStart": "case=EarlyTakeBack500",
                    "events": [e(9*S, "early-take-back-StreamReturned", {"private": "secret-fixture"})]}]}}
            raw = folder / "bookwave-diagnostics-test.json"
            raw.write_text(json.dumps(doc))
            report = drive.summarize(folder)
            a, b = report["windows"]
            self.assertEqual(("connect", "disconnect"), (a["phase"], b["phase"]))
            self.assertEqual(([2], [4], ["EarlyTakeBack500"]), (a["driveIds"], a["runIds"], a["cases"]))
            self.assertEqual({"offeredToRequestedMs": 20, "requestedToTrackVerifiedMs": 7880,
                              "requestedToA2dpPlayingMs": 8880}, a["earlyTakeBackDelays"])
            self.assertEqual("missing", a["bluetooth"]["coverage"])
            self.assertNotIn("secret-fixture", json.dumps(report))
            with self.assertRaises(ValueError):
                drive.save_report(report, raw)
            self.assertEqual(doc, json.loads(raw.read_text()))
            generated = folder / "bookwave-drive-summary.json"
            drive.save_report(report, generated)
            drive.save_report(report, generated)
            self.assertEqual(report, drive.summarize(folder))

    def test_matches_clock_only_with_an_unambiguous_independent_connection(self):
        bt = drive.Bluetooth()
        bt.links = [(T + 3600*S, "connected", 1)]
        self.assertEqual((-3600, "matched-app-and-HCI-connections", 1),
                         drive.hci_alignment(bt, [(T+20_000, "acl")], None))
        bt.links.append((T, "connected", 2))
        self.assertIsNone(drive.hci_alignment(bt, [(T, "acl")], None)[0])
        self.assertEqual((0, "explicit", 0), drive.hci_alignment(bt, [], 0))
        self.assertEqual("partial", drive.coverage_of([(T, T+S)], T-S, T+S))
        self.assertEqual("outside", drive.coverage_of([(T, T+S)], T-2*S, T-S))

    def test_reads_rotated_h4_records_and_first_media_after_accepted_restart(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            def acl(payload):
                l2 = struct.pack("<HH", len(payload), 0x41) + payload
                return b"\x02" + struct.pack("<HH", 0x2042, len(l2)) + l2
            def media(seq):
                return acl(struct.pack(">BBHII", 0x80, 96, seq, seq*1024, 1234) + b"\xfa\xbe")
            def h4(path, rows):
                with path.open("wb") as f:
                    f.write(b"btsnoop\0" + struct.pack(">II", 1, 1002))
                    for delta, direction, payload in rows:
                        f.write(struct.pack(">IIIIQ", len(payload), len(payload), direction, 0,
                                            T + delta + drive.SNOOP_EPOCH) + payload)
            older, newer = folder / "btsnoop_hci.log.last", folder / "btsnoop_hci.log"
            h4(older, [(i*25_000-500_000, 0, media(i)) for i in range(20)])
            h4(newer, [(0, 0, acl(b"\x10\x09\x04")), (5_000, 1, acl(b"\x12\x09")),
                       (500_000, 0, acl(b"\x20\x07\x04")), (510_000, 1, acl(b"\x22\x07")),
                       (520_000, 0, media(20)), (545_000, 0, media(21))])
            bt = drive.Bluetooth()
            bt.read(older)
            bt.read(newer)
            r = drive.radio_window(bt, bt.exchanges(), 0, T, T-500_000, T+545_000, T+20_000)
            self.assertEqual(["SUSPEND", "START"], [s["action"] for s in r["headsetSignalling"]])
            self.assertEqual(520, r["headsetSignalling"][1]["firstOutboundMediaMs"])
            self.assertEqual(500, r["nextOutboundPacketAfterRequestMs"])
            self.assertEqual(545, r["largestPacketGap"]["ms"])
            key, rows = next(iter(bt.media.items()))
            bt.media[(0x43, *key[1:])] = rows
            self.assertEqual("ambiguous", drive.radio_window(bt, [], 0, T, T-S, T+S)["referenceStream"])

    def test_perfetto_uses_clock_snapshots_limits_recording_coverage_and_drops_private_labels(self):
        def row(kind, at, name, dur=0):
            return dict(kind=kind, ts=str(at), name=name.encode().hex(), dur=str(dur))
        clocks = [{"kind": "clock", "a": "1000000", "b": str(T*1000)},
                  {"kind": "bounds", "a": "0", "b": "5000000000"},
                  {"kind": "start", "a": "1000000", "b": "0"}]
        marks = [row("mark", 1000000, "BookWave/4/HeadsetRoute/private-name"),
                 row("mix", 2000000, '{ pid=13 event="beginInterval" devices="AUDIO_DEVICE_OUT_BLUETOOTH_A2DP" }'),
                 row("loop", 3000000, "doSomeWork", 100000000)]
        with patch.object(drive, "query", side_effect=[clocks, [{"pid": "13"}], marks]):
            ranges, events = drive.perfetto("processor", "trace", [{"lo": T-S, "hi": T+S}])
        self.assertEqual("partial", drive.coverage_of(ranges, T-S, T+S))
        self.assertEqual([(T+1000, "mixer", "BookWave/A2DP/begin", 0), (T+2000, "player", "doSomeWork", 100)], events)


if __name__ == "__main__":
    unittest.main()
