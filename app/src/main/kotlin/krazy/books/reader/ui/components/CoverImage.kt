package krazy.books.reader.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImagePainter
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import coil.request.ImageRequest
import krazy.books.reader.R
import krazy.books.reader.data.coil.BookCoverRequest
import krazy.books.reader.model.BookFormat

/**
 * Global Rule #4:
 * Book covers and cover image views ALWAYS use FIT_XY (ContentScale.FillBounds) at 2:3 ratio,
 * everywhere, with no exceptions, using downsampled Coil requests.
 */
@Composable
fun CoverImage(
    uriString: String,
    format: BookFormat,
    cacheKey: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    coverPath: String = ""
) {
    val context = LocalContext.current
    val imageCacheKey = cacheKey.ifBlank { "$uriString#$coverPath" }
    val request = ImageRequest.Builder(context)
        .data(BookCoverRequest(uriString, format, cacheKey, coverPath))
        .memoryCacheKey(imageCacheKey)
        .diskCacheKey(imageCacheKey)
        .size(240, 360)
        .build()

    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
    ) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        ) {
            val state = painter.state
            if (state is AsyncImagePainter.State.Success) {
                SubcomposeAsyncImageContent(contentScale = ContentScale.FillBounds)
            } else {
                Image(
                    painter = painterResource(id = R.drawable.img_cover_placeholder),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
