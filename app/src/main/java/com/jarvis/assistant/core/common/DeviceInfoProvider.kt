package com.jarvis.assistant.core.common

import android.os.Build

data class DeviceTelemetry(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val primaryAbi: String,
    val packageId: String,
) {
    val displayDeviceName: String
        get() {
            val cleanManufacturer = manufacturer.trim()
            val cleanModel = model.trim()
            return if (cleanModel.startsWith(cleanManufacturer, ignoreCase = true)) {
                cleanModel
            } else {
                "$cleanManufacturer $cleanModel".trim()
            }.ifBlank { "Android Device" }
        }
}

object DeviceInfoProvider {
    fun current(): DeviceTelemetry = DeviceTelemetry(
        manufacturer = Build.MANUFACTURER.orEmpty(),
        model = Build.MODEL.orEmpty(),
        androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { "Unknown" },
        apiLevel = Build.VERSION.SDK_INT,
        primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "Unknown" },
        packageId = AppConstants.PACKAGE_ID,
    )
}
