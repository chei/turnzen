package dev.turnzen.app.ui.common

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.turnzen.goserver.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * A player's icon, its shape telling the server ([iconIsSquare]): a square with softened
 * corners on OGS, as OGS shows its pictures, and a circle on DGS. The picture they chose where
 * the server has one ([url]); otherwise their initial in colours made from their name
 * ([PlayerColors]), so every opponent is told apart at a glance on either server.
 * Decorative: the name next to it is what TalkBack reads.
 *
 * While a picture loads the square is empty, the page showing through: the initial would
 * otherwise flash up for a moment and be replaced. It shows only if the picture never comes.
 */
@Composable
fun PlayerIcon(
    url: String?,
    name: String,
    server: ServerId,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val cacheDir = LocalContext.current.cacheDir
    // Starts from the cache, so a row scrolled back into view does not start out empty. The
    // state is remembered per URL: produceState keeps its state across a key change and
    // restarts only the loader, so the board moving on to the next game kept drawing the
    // previous opponent's picture beside the new name.
    var image by remember(url) {
        mutableStateOf(url?.let(PlayerIcons::cached)?.let(Picture::Loaded) ?: Picture.Loading)
    }
    LaunchedEffect(url) {
        if (image is Picture.Loading) {
            image = url?.let { PlayerIcons.load(it, cacheDir) }?.let(Picture::Loaded) ?: Picture.None
        }
    }
    val tint = remember(server, name) { PlayerColors.of(playerColorKey(server, name)) }
    // Sized from the icon rather than the font scale, so a large system font cannot push the
    // letter out of its square; the name beside it scales as usual.
    val letterSize = with(LocalDensity.current) { (size * LETTER_RATIO).toSp() }
    val loaded = (image as? Picture.Loaded)?.bitmap
    val letter = image is Picture.None
    // The tint only behind the letter. Under a picture it showed as a coloured hairline
    // where the rounded clip's anti-aliased edge blends the two, and through any
    // transparent margin the picture has; on OGS a picture sits on the page, so here too.
    Box(
        modifier
            .size(size)
            .clip(if (iconIsSquare(server)) RoundedCornerShape(CORNER) else CircleShape)
            .then(if (letter) Modifier.background(tint.background) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (loaded != null) {
            Image(loaded, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (letter) {
            Text(
                initial(name),
                color = tint.letter,
                fontSize = letterSize,
                fontWeight = FontWeight.SemiBold,
                lineHeight = letterSize,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/** Where a player's picture stands: on its way, drawn, or not to be had (no URL, or the fetch failed). */
private sealed interface Picture {
    data object Loading : Picture

    data class Loaded(
        val bitmap: ImageBitmap,
    ) : Picture

    data object None : Picture
}

/**
 * What a player's colours are made from. A handle is unique on its server and only there:
 * the same name on DGS and OGS may be two people, so the server is part of the key.
 */
internal fun playerColorKey(
    server: ServerId,
    handle: String,
): String = "${server.value}:${handle.lowercase()}"

/**
 * Whether [server]'s players get a square icon. OGS shows its pictures as squares, so its
 * players get one; DGS has no pictures, and its players' initials sit in a circle. The shape
 * tells the servers apart at a glance, beside the row's server bar.
 */
internal fun iconIsSquare(server: ServerId): Boolean = server.value != "dgs"

/** The first letter or digit of [name], so "_kaya" shows K rather than an underscore. */
internal fun initial(name: String): String =
    (name.firstOrNull { it.isLetterOrDigit() } ?: name.firstOrNull())?.uppercase().orEmpty()

/** The letter's height against the square's: big enough to read as a mark, not as text. */
private const val LETTER_RATIO = 0.5f

/**
 * A light background and a dark letter for a player, both drawn from a hash of their key, so
 * the same opponent always gets the same pair. The same in light and dark theme: the icon is
 * the player's mark, not part of the page, and a light square reads on either.
 *
 * The hue carries most of the difference; lightness and saturation take a few steps from
 * other bits of the hash, so two players whose hues land close still differ. The letter is
 * the background's own hue, dark — related, so the pair reads as one mark, and at least
 * 5:1 against it at every step (WCAG asks 4.5:1 of body text).
 */
internal object PlayerColors {
    data class Tint(
        val background: Color,
        val letter: Color,
    )

    private val backgroundLightness = floatArrayOf(0.74f, 0.8f, 0.86f)
    private val backgroundSaturation = floatArrayOf(0.6f, 0.75f, 0.9f)
    private val letterLightness = floatArrayOf(0.15f, 0.2f)

    fun of(key: String): Tint {
        val hash = fnv1a(key)
        val hue = (hash % 360u).toFloat()
        val bits = hash / 360u
        val saturation = backgroundSaturation[(bits % 3u).toInt()]
        val lightness = backgroundLightness[(bits / 3u % 3u).toInt()]
        val letter = letterLightness[(bits / 9u % 2u).toInt()]
        return Tint(
            background = Color.hsl(hue, saturation, lightness),
            letter = Color.hsl(hue, 0.6f, letter),
        )
    }

    /** FNV-1a over the UTF-8 bytes: the same on every device and run, and well spread over short names. */
    private fun fnv1a(key: String): UInt {
        var hash = 2166136261u
        for (byte in key.encodeToByteArray()) {
            hash = (hash xor byte.toUByte().toUInt()) * 16777619u
        }
        return hash
    }
}

private val CORNER = 4.dp

/**
 * Fetches and keeps player icons. Decoded pictures stay in memory for as long as the process
 * lives — a handful of opponents, a few kilobytes each, so there is no eviction — and a failed
 * fetch is remembered there too, until the next start.
 *
 * The downloaded files are kept in the app's cache directory ([IconFiles]), so a cold start
 * draws the list with its pictures and without a request per opponent. After a week a file
 * is checked with a conditional request rather than downloaded again: players do change
 * their pictures (a Gravatar keeps its URL when it changes), but most do not, and a 304
 * carries no picture. A picture not needed for four weeks is deleted from the directory.
 * Android may also empty it when storage runs low, which costs nothing but a download.
 *
 * Plain [HttpURLConnection] rather than an image library: one small picture per opponent
 * does not earn a dependency.
 */
internal object PlayerIcons {
    /** Largest edge kept in memory for an icon; a list row draws it well under this. */
    const val ICON_EDGE = 128

    /** Largest edge kept for a picture shown on its own ([PlayerPictureDialog]). */
    const val PICTURE_EDGE = 512

    /** Anything bigger is not a player's picture, and is not downloaded. */
    private const val MAX_BYTES = 1024 * 1024

    private const val TIMEOUT_MILLIS = 15_000

    private const val DIR = "player-icons"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val icons = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun cached(url: String): ImageBitmap? = icons[url]?.takeIf { it.isCompleted }?.getCompleted()

    /** The picture at [url], decoded at most [maxEdge] px; a URL is always asked for at one size. */
    suspend fun load(
        url: String,
        cacheDir: File,
        maxEdge: Int = ICON_EDGE,
    ): ImageBitmap? = icons.computeIfAbsent(url) { scope.async { fromDiskOrNetwork(it, cacheDir, maxEdge) } }.await()

    private fun fromDiskOrNetwork(
        url: String,
        cacheDir: File,
        maxEdge: Int,
    ): ImageBitmap? {
        var image: ImageBitmap? = null
        // The picture is decoded as it is checked: a file that does not decode is not used.
        files(cacheDir).bytes(url) { bytes ->
            decode(bytes, maxEdge)?.also { image = it } != null
        }
        return image
    }

    @Volatile
    private var files: IconFiles? = null

    /**
     * The one [IconFiles] of the process. Pictures not needed for weeks are deleted when it is
     * made, before any is read, so the sweep never races a load.
     */
    private fun files(cacheDir: File): IconFiles =
        files ?: synchronized(this) {
            files ?: IconFiles(File(cacheDir, DIR), fetch = ::fetch).also {
                runCatching { it.forget() }
                files = it
            }
        }

    private fun fetch(
        url: String,
        validators: IconValidators,
    ): IconFetch =
        runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            validators.etag?.let { connection.setRequestProperty("If-None-Match", it) }
            validators.lastModified?.let { connection.setRequestProperty("If-Modified-Since", it) }
            try {
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> {
                        IconFetch.NotModified
                    }

                    HttpURLConnection.HTTP_OK -> {
                        connection.inputStream.use(::readSmall)?.let { bytes ->
                            IconFetch.Fetched(
                                bytes,
                                IconValidators(
                                    connection.getHeaderField("ETag"),
                                    connection.getHeaderField("Last-Modified"),
                                ),
                            )
                        } ?: IconFetch.Failed
                    }

                    else -> {
                        IconFetch.Failed
                    }
                }
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(IconFetch.Failed)

    /** The whole stream, or null once it grows past [MAX_BYTES]. */
    private fun readSmall(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
            if (out.size() > MAX_BYTES) return null
        }
    }

    private fun decode(
        bytes: ByteArray,
        maxEdge: Int,
    ): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}
