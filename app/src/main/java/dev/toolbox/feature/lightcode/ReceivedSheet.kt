package dev.toolbox.feature.lightcode

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import dev.toolbox.R
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.theme.ToolboxTheme
import java.io.IOException
import java.nio.ByteBuffer

/** 预览窗口里的内容。[text] 和 [picture] 只有一个不是 null。 */
private class PreviewContent(val fileName: String?, val text: ReceivedPreview.Text?, val picture: ImageBitmap?)

/**
 * 收完后弹出的预览：图片或文本，下面是「复制」，文件还有「保存到…」。关掉以后可以从结果卡再打开。
 *
 * @param picture 解码好的图片；还没解好、或收到的不是图片时为 null。
 */
@Composable
internal fun ReceivedSheet(
    receive: ReceiveUiState,
    picture: ImageBitmap?,
    accentColor: Color,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit,
) {
    val visible = receive.previewOpen && canPreview(receive, picture != null)
    val file = receive.progress.content as? TransferContent.File
    val current = if (visible) PreviewContent(file?.name, receive.preview as? ReceivedPreview.Text, picture) else null
    // 收起的过程中内容还要留着
    val shown = rememberLastNonNull(current)
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = accentColor,
        title = shown?.fileName ?: stringResource(R.string.lightcode_clip_label),
        closeContentDescription = stringResource(R.string.lightcode_close_preview),
    ) {
        if (shown == null) return@ToolSheet
        if (shown.picture != null) PreviewPicture(shown.picture) else shown.text?.let { PreviewText(it) }
        FollowedBy(
            value = outcomeText(receive.outcome),
            gap = 10.dp,
            above = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SheetButton(
                        text = stringResource(if (receive.outcome == ReceiveOutcome.COPIED) R.string.lightcode_copied else R.string.lightcode_copy),
                        onClick = onCopy,
                        accentColor = accentColor,
                        primary = true,
                        modifier = Modifier.weight(1f),
                        // 复制文件本身要等它写进缓存
                        enabled = receive.savedFile != null || copyText(receive.progress.content, receive.preview) != null,
                    )
                    if (shown.fileName != null) {
                        SheetButton(
                            text = stringResource(R.string.lightcode_save),
                            onClick = onSave,
                            accentColor = accentColor,
                            primary = false,
                            modifier = Modifier.weight(1f),
                            enabled = receive.savedFile != null,
                        )
                    }
                }
            },
        ) { (text, _) ->
            Text(text, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.onInk)
        }
    }
}

/** 按比例铺满宽度，太高的缩到 [PREVIEW_MAX_HEIGHT]。垫浅色底，透明的图片在深色卡片上也看得清。 */
@Composable
private fun PreviewPicture(picture: ImageBitmap) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val ratio = picture.width.toFloat() / picture.height
        val height = min(maxWidth / ratio, PREVIEW_MAX_HEIGHT)
        Image(
            bitmap = picture,
            contentDescription = stringResource(R.string.lightcode_picture_description),
            modifier = Modifier
                .size(width = height * ratio, height = height)
                .clip(ToolboxTheme.shapes.row)
                .background(ToolboxTheme.colors.card),
        )
    }
}

@Composable
private fun PreviewText(preview: ReceivedPreview.Text) {
    val text = preview.text
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val scroll = rememberScrollState()
    val shown = remember(text) { LightCodeFormat.previewText(text) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 长文本在这一块里滚，按钮一直看得见
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = PREVIEW_MAX_HEIGHT)
                .scrollEdgeFade(scroll, colors.inkFill)
                .verticalScroll(scroll),
        ) {
            Text(shown, style = typography.body, color = colors.onInk)
        }
        if (preview.limited || shown.length < text.length) {
            Text(stringResource(R.string.lightcode_result_truncated), style = typography.note, color = colors.onInkSecondary)
        }
    }
}

private val PREVIEW_MAX_HEIGHT = 420.dp

/** 解码后长边不超过这么多像素：很小的文件也可能写着极大的尺寸，不能照原样展开。 */
private const val PICTURE_MAX_SIDE = 2048

/** 把收到的图片解出来；解不出来返回 null。在后台线程上调用。 */
internal fun decodePicture(data: ByteArray): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
        val side = maxOf(info.size.width, info.size.height)
        decoder.setTargetSampleSize(((side + PICTURE_MAX_SIDE - 1) / PICTURE_MAX_SIDE).coerceAtLeast(1))
    }.asImageBitmap()
} catch (_: IOException) {
    null
}
