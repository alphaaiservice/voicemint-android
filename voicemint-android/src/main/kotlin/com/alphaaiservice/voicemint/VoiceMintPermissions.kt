package com.alphaaiservice.voicemint

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager

/**
 * The microphone permission, without an AndroidX dependency. With AndroidX,
 * prefer `registerForActivityResult(ActivityResultContracts.RequestPermission())`
 * with [MICROPHONE] (see the README).
 */
object VoiceMintPermissions {
    const val MICROPHONE: String = Manifest.permission.RECORD_AUDIO

    @JvmStatic
    fun hasMicrophone(context: Context): Boolean =
        context.checkSelfPermission(MICROPHONE) == PackageManager.PERMISSION_GRANTED

    /** Shows the system prompt; the answer arrives in `Activity.onRequestPermissionsResult(requestCode, …)`. */
    @JvmStatic
    fun requestMicrophone(activity: Activity, requestCode: Int) {
        activity.requestPermissions(arrayOf(MICROPHONE), requestCode)
    }

    /** True when the user said no before and the app should explain why it needs the microphone. */
    @JvmStatic
    fun shouldExplain(activity: Activity): Boolean = activity.shouldShowRequestPermissionRationale(MICROPHONE)
}
