package com.example.ui.components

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
import com.example.R
import com.example.data.coil.BookCoverRequest
import com.example.model.BookFormat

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
    shape: Shape = RoundedCornerShape(8.dp)
) {
    val context = LocalContext.current
    val request = ImageRequest.Builder(context)
        .data(BookCoverRequest(uriString, format, cacheKey))
        .size(240, 360) // Downsampled 2:3 cover
        .build()

    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.FillBounds, // Compose equivalent of ImageView.ScaleType.FIT_XY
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
