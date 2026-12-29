package io.github.sudame.horakore

import android.content.ContentResolver
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GalleryGrid(model: PhoneViewModel, gallery: Gallery) {
    val state = rememberLazyGridState(remember { model.lastSeen?.let(gallery::indexOf) ?: 0 })
    val scope = rememberCoroutineScope()
    var choosing by rememberSaveable { mutableStateOf(false) }
    val latestGallery by rememberUpdatedState(gallery)

    // 撮ったばかりの写真は一番上に増える。一番上を見ていたなら、そのまま一番上に付いていく。
    LaunchedEffect(gallery) { if (model.lastSeen == null && !state.isScrollInProgress) state.scrollToItem(0) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.firstVisibleItemIndex }.collect { (scrolling, index) ->
            if (!scrolling) model.lastSeen = if (index == 0) null else latestGallery.timeAt(index)
        }
    }

    val month by remember(gallery) {
        derivedStateOf {
            val index = state.firstVisibleItemIndex.coerceAtMost(gallery.entries.lastIndex)
            YearMonth.from(gallery.entries[index].date)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(month), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton({ scope.launch { state.scrollToItem(0) } }) { Text(stringResource(R.string.latest)) }
            TextButton({ choosing = true }) { Text(stringResource(R.string.jump)) }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items(
                gallery.entries,
                key = { if (it is Entry.Picture) it.photo.id else it.date.toString() },
                span = { GridItemSpan(if (it is Entry.Day) maxLineSpan else 1) },
                contentType = { it is Entry.Day },
            ) { entry ->
                when (entry) {
                    is Entry.Day -> DayHeader(entry.date)
                    is Entry.Picture -> PhotoCell(model, entry)
                }
            }
        }
    }

    if (choosing) {
        MonthSheet(gallery.months.keys, onDismiss = { choosing = false }) { chosen ->
            choosing = false
            scope.launch { state.scrollToItem(gallery.months.getValue(chosen)) }
        }
    }
}

@Composable
private fun DayHeader(date: LocalDate) {
    Column {
        HorizontalDivider(Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            date.format(if (date.year == LocalDate.now().year) DAY else DAY_WITH_YEAR),
            Modifier.padding(start = 16.dp, top = 10.dp, bottom = 8.dp),
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

private val DAY = DateTimeFormatter.ofPattern("M月d日(E)", Locale.JAPAN)
private val DAY_WITH_YEAR = DateTimeFormatter.ofPattern("yyyy年M月d日(E)", Locale.JAPAN)

@Composable
private fun label(month: YearMonth) = stringResource(R.string.year_month, month.year, month.monthValue)

@Composable
private fun PhotoCell(model: PhoneViewModel, entry: Entry.Picture) {
    val resolver = LocalContext.current.contentResolver
    val photo = entry.photo
    val uri = photo.uri
    val thumbnail by produceState(Thumbnails.cached(photo), photo) {
        if (value == null) value = Thumbnails.load(resolver, photo)
    }
    val description = stringResource(R.string.photo, entry.date.format(DAY_WITH_YEAR))
    val badge = when (uri) {
        model.sending -> R.string.badge_sending
        model.live -> R.string.badge_live
        else -> null
    }
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable { model.send(uri) }
            .semantics { contentDescription = description },
    ) {
        thumbnail?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (badge != null) {
            Box(Modifier.fillMaxSize().border(4.dp, MaterialTheme.colorScheme.primary))
            Text(
                stringResource(badge),
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(3.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MonthSheet(months: Set<YearMonth>, onDismiss: () -> Unit, onChoose: (YearMonth) -> Unit) {
    val years = remember(months) { months.groupBy { it.year }.toList() }
    ModalBottomSheet(onDismiss) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            items(years, key = { it.first }) { (year, inYear) ->
                Text(
                    stringResource(R.string.year, year),
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (month in inYear) {
                        OutlinedButton({ onChoose(month) }) { Text(stringResource(R.string.month, month.monthValue)) }
                    }
                }
            }
        }
    }
}

private object Thumbnails {
    private val cache = object : LruCache<Photo, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: Photo, value: Bitmap) = value.allocationByteCount
    }

    // 速く流したときに、通り過ぎた写真の読み込みで詰まらないように並列数を抑える。待っている間に画面から消えた分は読まない。
    private val dispatcher = Dispatchers.IO.limitedParallelism(4)

    fun cached(photo: Photo): Bitmap? = cache[photo]

    suspend fun load(resolver: ContentResolver, photo: Photo): Bitmap? = withContext(dispatcher) {
        try {
            resolver.loadThumbnail(photo.uri, Size(320, 320), null).also { cache.put(photo, it) }
        } catch (_: IOException) {
            null // 壊れた画像。枠だけ出しておく。
        }
    }
}
