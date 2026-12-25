package com.selecta.app

import android.Manifest
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Amber = Color(0xFFFFB443)
private val Mint = Color(0xFF5FE0C6)
private val Tile = Color(0xFF1C1A24)
private val Muted = Color(0xFFA8A3B8)

data class Media(val uri: Uri, val folder: Long, val folderName: String, val video: Boolean, val duration: Long)

private fun glyph(d: String) = ImageVector.Builder(
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).addPath(addPathNodes(d), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.White)).build()

private val IcRecent = glyph("M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zM11 6h2v5.5l4 2.4-1 1.7-5-3z")
private val IcAlbums = glyph("M2 6a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2zM6 17h12l-4-6-3 4-2-2z")
private val IcPlay = glyph("M7 4l13 8-13 8z")
private val IcBack = glyph("M15 3l2 2-7 7 7 7-2 2-9-9z")

private val cache = object : LruCache<Uri, Bitmap>(48 shl 20) {
    override fun sizeOf(key: Uri, value: Bitmap) = value.byteCount
}

private fun loadMedia(c: Context): List<Media> {
    val out = ArrayList<Media>()
    c.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
        arrayOf("_id", "bucket_id", "bucket_display_name", "media_type", "duration"),
        "media_type IN (1,3)", null, "date_modified DESC"
    )?.use {
        while (it.moveToNext()) {
            val video = it.getInt(3) == 3
            val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            out.add(Media(ContentUris.withAppendedId(base, it.getLong(0)), it.getLong(1),
                it.getString(2) ?: "Almacenamiento", video, it.getLong(4)))
        }
    }
    return out
}

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    private val picking get() = intent.action == Intent.ACTION_GET_CONTENT || intent.action == Intent.ACTION_PICK
    private val multiple get() = !picking || intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
    private val perms = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Amber, onPrimary = Color.Black,
                secondaryContainer = Tile, background = Color.Black, surface = Color.Black,
                surfaceContainer = Color.Black)) {
                Surface(Modifier.fillMaxSize()) { Gallery() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
    }

    private fun deliver(uris: List<Uri>) {
        val clip = ClipData.newUri(contentResolver, "media", uris[0])
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        val out = if (picking) Intent() else {
            val kind = uris.map { contentResolver.getType(it)?.substringBefore('/') ?: "*" }
                .distinct().singleOrNull() ?: "*"
            Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = if (kind == "*") "*/*" else "$kind/*"
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0])
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        }
        out.clipData = clip
        out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (picking) {
            if (uris.size == 1) out.data = uris[0]
            setResult(RESULT_OK, out)
            finish()
        } else startActivity(Intent.createChooser(out, "Compartir"))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Gallery() {
        val types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList()
            ?: listOfNotNull(intent.resolveType(contentResolver))
        fun allows(kind: String) = !picking || types.isEmpty() || types.any { it.startsWith("*") || it.contains(kind) }
        fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

        var media by remember { mutableStateOf(emptyList<Media>()) }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var filter by rememberSaveable { mutableIntStateOf(0) }
        var album by rememberSaveable { mutableStateOf<Long?>(null) }
        val picked = remember { mutableStateListOf<Uri>() }
        val albumsState = rememberLazyGridState()
        val t = tick
        val hasAny = remember(t) { perms.any { granted(it) } }
        val full = remember(t) { granted(perms[0]) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
        val openSettings: () -> Unit = {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        LaunchedEffect(Unit) { if (!hasAny) ask.launch(perms) }
        LaunchedEffect(t) { media = withContext(Dispatchers.IO) { loadMedia(this@MainActivity) } }

        val shown = media.filter {
            allows(if (it.video) "video" else "image") && (filter == 0 || it.video == (filter == 2))
        }
        val albums = shown.groupBy { it.folder }
        val list = if (album != null) albums[album].orEmpty() else shown
        BackHandler(album != null) { album = null }

        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Row(Modifier.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (album != null) IconButton({ album = null }) { Icon(IcBack, "Volver") }
                Text(
                    if (album != null) albums[album]?.first()?.folderName ?: "Álbum"
                    else if (tab == 0) "Recientes" else "Álbumes",
                    fontSize = 32.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (allows("image") && allows("video")) Row(
                Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("Todo", "Fotos", "Videos").forEachIndexed { i, label ->
                    FilterChip(filter == i, { filter = i }, { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Amber, selectedLabelColor = Color.Black))
                }
            }
            if (hasAny && !full) TextButton(openSettings) { Text("Acceso limitado. Permitir todo en Ajustes") }

            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                when {
                    !hasAny -> Column(Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Permite el acceso a tus fotos y videos para verlos aquí")
                        Button({ ask.launch(perms) }, Modifier.padding(top = 16.dp)) { Text("Dar acceso") }
                        TextButton(openSettings) { Text("Abrir Ajustes") }
                    }
                    shown.isEmpty() -> Text("No hay archivos aquí todavía", Modifier.align(Alignment.Center), color = Muted)
                    tab == 1 && album == null -> LazyVerticalGrid(
                        GridCells.Fixed(2), state = albumsState, contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        items(albums.values.toList(), key = { it[0].folder }) { a ->
                            Column(Modifier.clickable { album = a[0].folder }) {
                                Box(Modifier.width(52.dp).height(8.dp)
                                    .background(Amber, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)))
                                Thumb(a[0].uri, Modifier.fillMaxWidth().aspectRatio(1f)
                                    .clip(RoundedCornerShape(0.dp, 18.dp, 18.dp, 18.dp)))
                                Text(a[0].folderName, Modifier.padding(top = 6.dp), fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${a.size} archivos", color = Muted, fontSize = 13.sp)
                            }
                        }
                    }
                    else -> key(tab, album) {
                        LazyVerticalGrid(
                            GridCells.Adaptive(112.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(list, key = { it.uri }) { m ->
                                val n = picked.indexOf(m.uri) + 1
                                Box(Modifier.aspectRatio(1f).clickable {
                                    if (!multiple) deliver(listOf(m.uri))
                                    else if (!picked.remove(m.uri)) picked.add(m.uri)
                                }) {
                                    Thumb(m.uri, Modifier.fillMaxSize().padding(if (n > 0) 10.dp else 0.dp)
                                        .clip(RoundedCornerShape(if (n > 0) 16.dp else 0.dp)))
                                    if (m.video) Row(
                                        Modifier.align(Alignment.BottomStart).padding(6.dp)
                                            .background(Color(0xB3000000), CircleShape).padding(6.dp, 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(IcPlay, "Video", Modifier.size(10.dp), tint = Mint)
                                        Text(" %d:%02d".format(m.duration / 60000, m.duration / 1000 % 60),
                                            fontSize = 11.sp, color = Color.White)
                                    }
                                    if (n > 0) Box(
                                        Modifier.align(Alignment.TopEnd).padding(4.dp).size(26.dp)
                                            .background(Amber, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) { Text("$n", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                                }
                            }
                        }
                    }
                }
            }
            if (picked.isNotEmpty()) Button(
                { deliver(picked.toList()) },
                Modifier.fillMaxWidth().padding(16.dp, 8.dp).height(52.dp)
            ) {
                Text(if (picking) "Usar selección (${picked.size})" else "Compartir (${picked.size})",
                    fontWeight = FontWeight.Bold)
            }
            NavigationBar {
                listOf("Recientes" to IcRecent, "Álbumes" to IcAlbums).forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(tab == i, { tab = i; album = null }, { Icon(icon, null) }, label = { Text(label) })
                }
            }
        }
    }
}

@Composable
private fun Thumb(uri: Uri, modifier: Modifier) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(cache.get(uri), uri) {
        value = cache.get(uri) ?: withContext(Dispatchers.IO) {
            runCatching { resolver.loadThumbnail(uri, Size(360, 360), null) }.getOrNull()?.also { cache.put(uri, it) }
        }
    }
    Box(modifier.background(Tile)) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
