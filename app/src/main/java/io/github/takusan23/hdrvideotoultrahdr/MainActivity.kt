package io.github.takusan23.hdrvideotoultrahdr

import android.R.attr.viewportHeight
import android.R.attr.viewportWidth
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.opengl.Matrix
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.contentValuesOf
import androidx.core.graphics.createBitmap
import io.github.takusan23.hdrvideotoultrahdr.opengl.OpenGlRenderer
import io.github.takusan23.hdrvideotoultrahdr.opengl.TextureRendererSurfaceTexture
import io.github.takusan23.hdrvideotoultrahdr.ui.theme.HDRVideoToUltraHDRTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.nio.Buffer
import java.nio.ByteBuffer

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HDRVideoToUltraHDRTheme {
                MainScreen()
            }
        }
    }
}

@Composable
private fun MainScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 動画
    val videoDurationMs = remember { mutableLongStateOf(0L) }
    val currentPositionMs = remember { mutableLongStateOf(0L) }
    val videoWidth = remember { mutableIntStateOf(0) }
    val videoHeight = remember { mutableIntStateOf(0) }

    // OpenGL ES とか
    val renderer = remember { mutableStateOf<OpenGlRenderer?>(null) }
    var surfaceTexture = remember<TextureRendererSurfaceTexture?> { null }
    var videoDecoder = remember<VideoDecoder?> { null }

    fun draw(isSave: Boolean = false) {
        val processor = renderer.value ?: return
        val surfaceTexture = surfaceTexture ?: return
        val videoDecoder = videoDecoder ?: return

        scope.launch(Dispatchers.Default) {

            // 時間を進める
            videoDecoder.seekTo(seekToMs = currentPositionMs.longValue)

            // 描画する
            val glReadPixelsResult = processor.drawOneshotAndGlReadPixels(
                width = videoWidth.intValue,
                height = videoHeight.intValue
            ) {
                drawSurfaceTexture(
                    surfaceTexture = surfaceTexture,
                    onTransform = { mvpMatrix ->
                        // glReadPixels すると上下逆さまになるので、OpenGL で描画する時点で反転させておく
                        if (isSave) {
                            Matrix.scaleM(mvpMatrix, 0, 1f, -1f, 1f)
                        }
                    }
                )
            }

            // 保存する場合
            if (isSave) {

                // 一時的にファイルに保存
                val rgba1010102File = context.getExternalFilesDir(null)!!
                    .resolve("rgba1010102")
                    .apply { writeBytes(glReadPixelsResult) }

                // 完成品パスも
                val resultFile = context.getExternalFilesDir(null)!!
                    .resolve("ultrahdr_${System.currentTimeMillis()}.jpg")

                // C++ で書いた libultrahdr を呼び出す
                // resultPath に UltraHDR 画像ができる
                LibUltraHdr.createUltraHdr(
                    width = videoWidth.intValue,
                    height = videoHeight.intValue,
                    rgba1010102PixelPath = rgba1010102File.path,
                    resultPath = resultFile.path
                )

                // UltraHDR として Google フォトで認識されない問題を修正
                // 一回 Bitmap にして保存すると治る
                val libUltraHdrBitmap = BitmapFactory.decodeFile(resultFile.path)
                // Pictures/HDRVideoToUltraHdr フォルダに保存
                val fileContentValues = contentValuesOf(
                    MediaStore.Images.ImageColumns.DISPLAY_NAME to resultFile.name,
                    MediaStore.Images.ImageColumns.RELATIVE_PATH to "${Environment.DIRECTORY_PICTURES}/HDRVideoToUltraHdr"
                )
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, fileContentValues)!!
                context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                    libUltraHdrBitmap.compress(Bitmap.CompressFormat.JPEG, 95, outputStream)
                }

                // 消す
                rgba1010102File.delete()
                resultFile.delete()
            }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            uri ?: return@rememberLauncherForActivityResult

            // 動画情報
            MediaMetadataRetriever().use { retriever ->
                context.contentResolver.openFileDescriptor(uri, "r")?.use {
                    retriever.setDataSource(it.fileDescriptor)
                }
                videoDurationMs.longValue = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
                videoWidth.intValue = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
                videoHeight.intValue = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            }

            scope.launch {
                // OpenGL を待つ
                val processor = snapshotFlow { renderer.value }.filterNotNull().first()

                // デコーダーを用意する
                surfaceTexture = TextureRendererSurfaceTexture(processor.generateTextureId())
                videoDecoder = VideoDecoder().apply {
                    prepare(context, uri, surfaceTexture.surface)
                }

                draw()
            }
        }
    )

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            Button(onClick = {
                videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            }) {
                Text("動画選択")
            }

            if (videoWidth.intValue != 0 && videoHeight.intValue != 0) {
                AndroidExternalSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.7f),
                    surfaceSize = IntSize(videoWidth.intValue, videoHeight.intValue)
                ) {
                    onSurface { surface, _, _ ->
                        // OpenGL ES 用意
                        renderer.value = OpenGlRenderer(videoWidth.intValue, videoHeight.intValue, surface).apply { prepare() }
                        // 破棄されたら破棄
                        surface.onDestroyed {
                            scope.launch {
                                renderer.value?.destroy()
                                renderer.value = null
                            }
                        }
                    }
                }
            }

            Slider(
                value = currentPositionMs.longValue.toFloat(),
                valueRange = 0f..videoDurationMs.longValue.toFloat(),
                onValueChange = {
                    currentPositionMs.longValue = it.toLong()
                    // プレビュー更新
                    draw()
                }
            )

            Button(onClick = { draw(isSave = true) }) {
                Text("UltraHDR にして保存")
            }
        }
    }
}