package net.adnan120hz.camera26

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reviews the original stored media. The decoded bitmap is used only for display. */
class CaptureReviewActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase.cameraEnglishContext())
    }

    private var player: VideoView? = null
    private var playing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }
        val mime = contentResolver.getType(uri) ?: "image/*"
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent { Review(uri, mime) }
    }

    override fun onPause() {
        super.onPause()
        if (playing) player?.pause()
        playing = false
    }

    override fun onDestroy() {
        player?.stopPlayback()
        player = null
        super.onDestroy()
    }

    @Composable
    private fun Review(uri: Uri, mime: String) {
        val isVideo = mime.startsWith("video/")
        Column(
            Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReviewAction("Back", ::finish)
                ReviewAction("Open in Gallery") {
                    runCatching {
                        startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (isVideo) {
                    var ready by remember { mutableStateOf(false) }
                    var failed by remember { mutableStateOf(false) }
                    AndroidView(factory = { context ->
                        VideoView(context).apply {
                            player = this
                            setOnPreparedListener { ready = true }
                            setOnCompletionListener { playing = false }
                            setOnErrorListener { _, _, _ ->
                                playing = false
                                failed = true
                                true
                            }
                            setVideoURI(uri)
                        }
                    }, modifier = Modifier.fillMaxSize())
                    when {
                        failed -> Text("This video cannot be played here.", color = Color.White)
                        ready -> Row(
                            Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = 0.7f))
                        ) {
                            ReviewAction(if (playing) "Pause" else "Play") {
                                player?.let {
                                    if (playing) it.pause() else it.start()
                                    playing = !playing
                                }
                            }
                        }
                    }
                } else {
                    val image = produceState<Pair<Boolean, Bitmap?>>(false to null, uri) {
                        val displayWidth = resources.displayMetrics.widthPixels
                        val displayHeight = resources.displayMetrics.heightPixels
                        val bitmap = withContext(Dispatchers.IO) {
                            runCatching {
                                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                                    val src = info.size
                                    val scale = minOf(1f, displayWidth.toFloat() / src.width, displayHeight.toFloat() / src.height)
                                    decoder.setTargetSize((src.width * scale).toInt().coerceAtLeast(1),
                                        (src.height * scale).toInt().coerceAtLeast(1))
                                }
                            }.getOrNull()
                        }
                        value = true to bitmap
                    }.value
                    val bitmap = image.second
                    if (bitmap != null) {
                        Image(remember(bitmap) { bitmap.asImageBitmap() }, "Saved photo",
                            Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else if (image.first) {
                        Text("Open this photo in Gallery to view it.", color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewAction(label: String, action: () -> Unit) {
    Text(label, color = Color.White, fontSize = 14.sp,
        modifier = Modifier.clickable(onClick = action).padding(horizontal = 12.dp, vertical = 16.dp))
}
