package shop.diasplits.lister.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen camera that keeps going: tap the shutter for each photo, then Done.
 * Returns the photo files in the order they were taken.
 */
@Composable
fun MultiCameraDialog(onDone: (List<File>) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        if (!ok) onCancel()
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (allowed) CameraBody(onDone, onCancel)
        }
    }
}

@Composable
private fun CameraBody(onDone: (List<File>) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val shots = remember { mutableStateListOf<File>() }
    val capture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val flash = remember { Animatable(0f) }
    val listState = rememberLazyListState()
    val dir = remember { File(ctx.cacheDir, "camera").apply { mkdirs() } }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { c ->
                PreviewView(c).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    val future = ProcessCameraProvider.getInstance(c)
                    future.addListener({
                        runCatching {
                            val provider = future.get()
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(surfaceProvider) }
                            provider.unbindAll()
                            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                        }.onFailure { error = "Camera couldn't start: ${it.message}" }
                    }, ContextCompat.getMainExecutor(c))
                }
            },
            onRelease = { runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() } },
            modifier = Modifier.fillMaxSize(),
        )
        // white blink when a photo is taken
        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.value)))

        // top bar
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text("Cancel", color = Color.White, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.weight(1f))
            Surface(shape = CircleShape, color = Color(0xCCF48FB1)) {
                Text(
                    if (shots.isEmpty()) "Tap the button for each photo" else "${shots.size} photo${if (shots.size == 1) "" else "s"} ✿",
                    color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        // Dialogs often get no navigation-bar insets, so keep clear of the home/back buttons either way.
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = maxOf(navInset, 64.dp) + 20.dp)) {
            error?.let { Text(it, color = Color(0xFFFFB4C6), modifier = Modifier.padding(16.dp)) }
            // thumbnails (tap one to remove it)
            if (shots.isNotEmpty()) {
                LazyRow(
                    state = listState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().height(76.dp).padding(horizontal = 16.dp),
                ) {
                    itemsIndexed(shots, key = { _, f -> f.path }) { i, f ->
                        Box {
                            AsyncImage(
                                model = f, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.size(68.dp).clip(RoundedCornerShape(14.dp))
                                    .border(2.dp, Color.White, RoundedCornerShape(14.dp))
                                    .clickable { shots.removeAt(i); f.delete() },
                            )
                            Text(
                                "✕", color = Color.White, fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                                    .background(Color(0x99000000), CircleShape).padding(horizontal = 5.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                // shutter
                Box(
                    Modifier.size(78.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f))
                        .border(BorderStroke(4.dp, Color.White), CircleShape)
                        .clickable(enabled = !busy) {
                            busy = true
                            val f = File(dir, "shot_${System.currentTimeMillis()}.jpg")
                            scope.launch { flash.snapTo(0.7f); flash.animateTo(0f, tween(220)) }
                            capture.takePicture(
                                ImageCapture.OutputFileOptions.Builder(f).build(),
                                ContextCompat.getMainExecutor(ctx),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                                        shots.add(f); busy = false
                                        scope.launch { listState.animateScrollToItem(shots.lastIndex) }
                                    }
                                    override fun onError(e: ImageCaptureException) {
                                        error = "Photo failed: ${e.message}"; busy = false
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(58.dp).clip(CircleShape).background(Color(0xFFF48FB1))) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (shots.isNotEmpty()) Button(
                        onClick = { onDone(shots.toList()) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFFA8235A)),
                    ) { Text("Done") }
                }
            }
        }
    }
}
