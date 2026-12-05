package net.adnan120hz.camera26

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun NativeVideoPreview(
    profile: NativeVideoProfile,
    modifier: Modifier = Modifier,
    onSurface: (SurfaceTexture?, Int, Int) -> Unit
) {
    val callback = rememberUpdatedState(onSurface)
    key(profile.cameraId, profile.previewSize) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    fun fitPreview(width: Int, height: Int) {
                        if (width == 0 || height == 0) return
                        val buffer = profile.previewSize
                        val sideways = profile.sensorOrientation % 180 != 0
                        val rotatedWidth = if (sideways) buffer.height else buffer.width
                        val rotatedHeight = if (sideways) buffer.width else buffer.height
                        val scale = maxOf(width.toFloat() / rotatedWidth, height.toFloat() / rotatedHeight)
                        val cx = width / 2f
                        val cy = height / 2f
                        val matrix = Matrix().apply {
                            // TextureView already applies sensor orientation.
                            setScale(scale * rotatedWidth / width, scale * rotatedHeight / height, cx, cy)
                        }
                        setTransform(matrix)
                    }

                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                            surface.setDefaultBufferSize(profile.previewSize.width, profile.previewSize.height)
                            fitPreview(width, height)
                            callback.value(surface, width, height)
                        }

                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                            fitPreview(width, height)
                            callback.value(surface, width, height)
                        }

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            callback.value(null, 0, 0)
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = modifier
        )
    }
}

internal fun NativeVideoProfile.meteringPoint(point: Offset, width: Int, height: Int): Offset {
    if (width <= 0 || height <= 0) return Offset(0.5f, 0.5f)
    val sideways = sensorOrientation % 180 != 0
    val bufferWidth = if (sideways) previewSize.height else previewSize.width
    val bufferHeight = if (sideways) previewSize.width else previewSize.height
    val scale = maxOf(width.toFloat() / bufferWidth, height.toFloat() / bufferHeight)
    val drawnWidth = bufferWidth * scale
    val drawnHeight = bufferHeight * scale
    val x = (point.x - (width - drawnWidth) / 2) / drawnWidth
    val y = (point.y - (height - drawnHeight) / 2) / drawnHeight
    return when (sensorOrientation) {
        90 -> Offset(y, 1 - x)
        180 -> Offset(1 - x, 1 - y)
        270 -> Offset(1 - y, x)
        else -> Offset(x, y)
    }
}
