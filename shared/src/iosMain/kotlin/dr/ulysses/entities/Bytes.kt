@file:OptIn(ExperimentalForeignApi::class)

package dr.ulysses.entities

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSData

internal fun NSData.toBytes(): ByteArray = bytes?.reinterpret<ByteVar>()?.readBytes(length.toInt()) ?: ByteArray(0)
