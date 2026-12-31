const offer = window.location.hash.slice(1);
const offerShape = /^v1\/[0-9.]{7,15}\/[0-9]{1,5}\/[A-Za-z0-9_-]{43}\/[A-Za-z0-9_-]{43}$/;
const pairPath = window.location.pathname.replace(/\/$/, "");
const packages = {
    "/pair-tv": "org.homebord.bookwave",
    "/pair-tv/debug": "org.homebord.bookwave.debug",
};
const packageName = packages[pairPath];

if (packageName && offerShape.test(offer)) {
    const link = document.getElementById("open-bookwave");
    link.href = `intent://pair/${offer}#Intent;scheme=bookwave-tv;package=${packageName};end`;
    link.hidden = false;
}
