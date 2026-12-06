package com.hanreader.app.writing

/** Loading state for the offline stroke-order data used by the writing pad. */
enum class StrokeDataStatus {
    Idle,
    Loading,
    Ready,
    Missing,
    Error,
}
