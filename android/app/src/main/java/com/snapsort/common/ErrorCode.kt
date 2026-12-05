package com.snapsort.common

/**
 * Error codes shared by the native layer and JS (docs/specs/detailed-design.md 5-2-2).
 * [code] (= the enum name) is the string that crosses the JS boundary; the JS side maps it to
 * user-facing text in src/messages.ts (added together with the screens in a later feature).
 */
enum class ErrorCode {
    // Whole-run errors
    SETTINGS_INCOMPLETE,
    FOLDER_PERMISSION_LOST,
    MODEL_INVALID,

    // Per-photo errors
    DECODE_ERROR,
    INFERENCE_ERROR,
    FILE_NOT_FOUND,
    NETWORK_UNAVAILABLE,
    CREDENTIALS_ERROR,
    UPLOAD_NETWORK_ERROR,
    UPLOAD_SERVER_ERROR,
    UPLOAD_FORBIDDEN,
    UPLOAD_BUCKET_ERROR,
    UPLOAD_UNKNOWN_ERROR,

    // TurboModule / camera errors
    E_BATCH_RUNNING,
    E_PICK_FAILED,
    E_NO_ACTIVITY,
    E_FOLDER_NOT_SET,
    E_CAMERA_UNAVAILABLE,
    E_CAPTURE_FAILED,
    E_UNEXPECTED,
    ;

    /** Error code string sent to JS (same as [name]). */
    val code: String get() = name
}
