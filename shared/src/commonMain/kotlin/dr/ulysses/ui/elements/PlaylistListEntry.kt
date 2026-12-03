package dr.ulysses.ui.elements

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kristine.shared.generated.resources.Res
import kristine.shared.generated.resources.compose_multiplatform
import org.jetbrains.compose.resources.painterResource

@Composable
fun PlaylistListEntry(
    image: ByteArray? = null,
    name: String = "Unnamed Playlist",
    onClick: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                onClick = onClick
            )
    ) {
        val placeholder = painterResource(Res.drawable.compose_multiplatform)
        // Coil decodes off the main thread, scaled down to the row's size, and shows the placeholder for broken art
        AsyncImage(
            model = image,
            placeholder = placeholder,
            error = placeholder,
            fallback = placeholder,
            contentDescription = "Art",
            modifier = Modifier
                .padding(8.dp)
                .size(64.dp)
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .padding(8.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            Text(
                text = name,
                style = TextStyle(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            )
        }
    }
}
