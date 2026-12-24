package com.offlinequiz.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinequiz.app.data.PdfPageRenderer
import com.offlinequiz.app.model.PageArea
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PdfPageDialog(
    file: File,
    pages: List<Int>,
    marks: Map<Int, PageArea> = emptyMap(),
    initialPage: Int? = null,
    title: String = "来源原卷",
    onDismiss: () -> Unit
) {
    val safePages = remember(pages) { pages.distinct().sorted().ifEmpty { listOf(1) } }
    var index by remember(file, safePages, initialPage) {
        mutableIntStateOf(initialPage?.let { safePages.indexOf(it) }?.coerceAtLeast(0) ?: 0)
    }
    val pageNumber = safePages[index.coerceIn(0, safePages.lastIndex)]
    val area = marks[pageNumber]
    val bitmapState = remember { mutableStateOf<Bitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(file, pageNumber, area) {
        loading = true
        error = null
        bitmapState.value = null
        val result = withContext(Dispatchers.IO) {
            runCatching { PdfPageRenderer.renderMarked(file, pageNumber, area) }
        }
        result.onSuccess { bitmapState.value = it }
            .onFailure { error = it.message ?: "无法预览原页" }
        loading = false
    }

    DisposableEffect(Unit) {
        onDispose {
            bitmapState.value?.recycle()
            bitmapState.value = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize().then(rememberRevealModifier(pageNumber))) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "第 $pageNumber 页 · 双击或双指缩放",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clipToBounds()
                        .background(Color(0xFF2B2B2B)),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        loading -> CircularProgressIndicator(color = Color.White)
                        error != null -> Text(
                            error.orEmpty(),
                            color = Color.White,
                            modifier = Modifier.padding(24.dp)
                        )
                        bitmapState.value != null -> SourcePage(bitmapState.value!!, pageNumber, area, title)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { index -= 1 },
                        enabled = index > 0
                    ) { Text("上一页") }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "第 ${index + 1} / ${safePages.size} 个来源页",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { index += 1 },
                        enabled = index < safePages.lastIndex
                    ) { Text("下一页") }
                }
            }
        }
    }
}

@Composable
private fun SourcePage(bitmap: Bitmap, page: Int, area: PageArea?, title: String) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    fun widthZoom(view: IntSize) = (bitmap.height.toFloat() * view.width /
        (bitmap.width * view.height.coerceAtLeast(1))).coerceIn(1f, 32f)
    fun update(view: IntSize, point: Offset, pan: Offset, target: Float) {
        val next = target.coerceIn(1f, maxOf(6f, widthZoom(view) * 2))
        val ratio = next / zoom
        val focus = point - Offset(view.width / 2f, view.height / 2f)
        val shifted = offset * ratio + focus * (1f - ratio) + pan
        val fit = minOf(view.width.toFloat() / bitmap.width, view.height.toFloat() / bitmap.height)
        val dx = maxOf(0f, (bitmap.width * fit * next - view.width) / 2)
        val dy = maxOf(0f, (bitmap.height * fit * next - view.height) / 2)
        offset = Offset(shifted.x.coerceIn(-dx, dx), shifted.y.coerceIn(-dy, dy))
        zoom = next
    }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "${title}第 $page 页",
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
            .onSizeChanged { view ->
                if (area == null || view.width < 1 || view.height < 1) {
                    zoom = if (bitmap.height > 2.5f * bitmap.width) widthZoom(view) else 1f
                    offset = Offset(0f, view.height * (zoom - 1f) / 2)
                } else {
                    val fit = minOf(view.width.toFloat() / bitmap.width, view.height.toFloat() / bitmap.height)
                    val w = bitmap.width * fit
                    val h = bitmap.height * fit
                    val scale = widthZoom(view) * (.89f / area.width).coerceIn(1f, 2f)
                    val center = Offset((.5f - (area.left + area.right) / 2f) * w,
                        (.5f - minOf((area.top + area.bottom) / 2f, area.top + view.height / (h * scale) * .42f)) * h)
                    zoom = 1f
                    offset = Offset.Zero
                    update(view, Offset(view.width / 2f, view.height / 2f), center * scale, scale)
                }
            }
            .pointerInput(bitmap) {
                detectTapGestures(onDoubleTap = {
                    update(size, it, Offset.Zero, if (zoom > 1f) 1f else maxOf(widthZoom(size), 2.5f))
                })
            }
            .pointerInput(bitmap) {
                detectTransformGestures { point, pan, scale, _ -> update(size, point, pan, zoom * scale) }
            }
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = offset.x
                translationY = offset.y
            }
    )
}
