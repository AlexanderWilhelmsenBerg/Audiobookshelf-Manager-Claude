package com.example.shelfplayer.core.model.settings

/** AUTH-002 / SET-002. A saved profile's cover-first presentation preferences. */
data class ChildModeSettings(
    val enabled: Boolean = false,
    val coverSize: ChildCoverSize = ChildCoverSize.Large,
    val hiddenLabels: Set<ChildCardLabel> = emptySet(),
) {
    fun shows(label: ChildCardLabel): Boolean = label !in hiddenLabels
}

enum class ChildCoverSize { Medium, Large, ExtraLarge }

enum class ChildCardLabel { Title, Author, Series, ReadingInfo }
