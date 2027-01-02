package eu.kanade.presentation.manga

enum class DownloadAction(val limit: Int = Int.MAX_VALUE) {
    NEXT_1_CHAPTER(1),
    NEXT_5_CHAPTERS(5),
    NEXT_10_CHAPTERS(10),
    NEXT_25_CHAPTERS(25),
    UNREAD_CHAPTERS,
    BOOKMARKED_CHAPTERS,
}

enum class EditCoverAction {
    EDIT,
    DELETE,
    ADD_TO_LIBRARY,
}

enum class MangaScreenItem {
    INFO_BOX,
    ACTION_ROW,

    // SY -->
    METADATA_INFO,

    // SY <--
    DETAILS_CARD,
    DESCRIPTION_WITH_TAG,

    // SY -->
    INFO_BUTTONS,
    CHAPTER_PREVIEW_LOADING,
    CHAPTER_PREVIEW_ROW,
    CHAPTER_PREVIEW_MORE,

    // SY <--
    CHAPTER_HEADER,
    CHAPTER,

    // KMK -->
    RELATED_MANGAS,
    // KMK <--
}
