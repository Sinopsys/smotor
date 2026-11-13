package dev.local.smotor

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val RUSSIAN = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
private const val LATIN = "abcdefghijklmnopqrstuvwxyz"
private const val DIGITS = "1234567890"
private const val KEYS_PER_ROW = 9

/**
 * Space to the left of the first card inside a results row. A focused card
 * grows and glows past its own bounds, and the row clips whatever leaves it.
 */
private val RowInset = 24.dp

/** Loading state of the Internet Archive results. */
private sealed interface ArchiveResults {
    data object Loading : ArchiveResults
    data object Failed : ArchiveResults
    data class Ready(val found: List<Found>) : ArchiveResults
}

/**
 * Search over the library and the Internet Archive. Letters come from an
 * on-screen keyboard or from the remote's microphone.
 */
@Composable
fun SearchScreen(
    titles: List<Title>,
    query: String,
    onQuery: (String) -> Unit,
    onOpen: (Title) -> Unit,
    onFound: (Found) -> Unit,
) {
    var voiceTrouble by remember { mutableStateOf(false) }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onQuery)
    }
    fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Что найти?")
        try {
            voice.launch(intent)
            voiceTrouble = false
        } catch (e: ActivityNotFoundException) {
            voiceTrouble = true
        }
    }

    val inLibrary = remember(titles, query) { searchLibrary(titles, query) }

    // The Archive is asked once typing pauses, not for every letter.
    var archive by remember { mutableStateOf<ArchiveResults>(ArchiveResults.Loading) }
    LaunchedEffect(query) {
        archive = ArchiveResults.Loading
        if (query.isNotBlank()) delay(700)
        archive = try {
            ArchiveResults.Ready(Api.discover(query.trim()))
        } catch (e: Exception) {
            ArchiveResults.Failed
        }
    }

    Row(Modifier.fillMaxSize().background(Background).padding(top = 34.dp)) {
        Column(Modifier.width(408.dp).padding(start = Edge)) {
            Text("Поиск", color = Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                query.ifEmpty { "Название, жанр или актёр" },
                color = if (query.isEmpty()) Dim else Color.White,
                fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp).height(70.dp),
            )
            Keyboard(
                onType = { onQuery(query + it) },
                onErase = { onQuery(query.dropLast(1)) },
                onClear = { onQuery("") },
                onVoice = ::listen,
            )
            if (voiceTrouble) {
                Text(
                    "На этом телевизоре нет голосового ввода", color = Color(0xFFFF7B72), fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 28.dp - RowInset)) {
            ResultLabel(if (query.isBlank()) "Библиотека" else "В библиотеке")
            if (inLibrary.isEmpty()) {
                ResultNote("Ничего не найдено")
            } else {
                val firstTitle = remember { FocusRequester() }
                LazyRow(
                    modifier = Modifier.enterAtCard(firstTitle),
                    contentPadding = PaddingValues(start = RowInset, end = Edge, top = 13.dp, bottom = 13.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(inLibrary, key = { _, title -> title.id }) { index, title ->
                        PosterCard(title, if (index == 0) Modifier.focusRequester(firstTitle) else Modifier) { onOpen(title) }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            ResultLabel(if (query.isBlank()) "Internet Archive: популярное" else "Internet Archive")
            when (val results = archive) {
                ArchiveResults.Loading -> ResultNote("Ищу…")
                ArchiveResults.Failed -> ResultNote("Internet Archive не ответил")
                is ArchiveResults.Ready -> if (results.found.isEmpty()) {
                    ResultNote("Ничего не найдено")
                } else {
                    val firstFound = remember { FocusRequester() }
                    LazyRow(
                        modifier = Modifier.enterAtCard(firstFound),
                        contentPadding = PaddingValues(start = RowInset, end = Edge, top = 13.dp, bottom = 13.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(results.found, key = { _, found -> found.id }) { index, found ->
                            ArchiveCard(found, if (index == 0) Modifier.focusRequester(firstFound) else Modifier) { onFound(found) }
                        }
                    }
                }
            }
        }
    }
}

/** Titles whose name, genres or people contain every word of the query; all of them for an empty query. */
private fun searchLibrary(titles: List<Title>, query: String): List<Title> {
    val words = query.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
    return titles.filter { it.playable }.filter { title ->
        val meta = title.meta
        val text = buildString {
            append(title.name).append(' ')
            if (meta != null) {
                append(meta.title).append(' ').append(meta.originalTitle).append(' ')
                append(meta.genres.joinToString(" ")).append(' ')
                append(meta.directors.joinToString(" ")).append(' ')
                append(meta.cast.joinToString(" ") { it.name })
            }
        }.lowercase(Locale.ROOT)
        words.all { it in text }
    }
}

@Composable
private fun ResultLabel(text: String) {
    Text(text, color = Soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = RowInset))
}

@Composable
private fun ResultNote(text: String) {
    Text(text, color = Dim, fontSize = 15.sp, modifier = Modifier.padding(start = RowInset, top = 13.dp, bottom = 13.dp))
}

@Composable
private fun Keyboard(onType: (String) -> Unit, onErase: () -> Unit, onClear: () -> Unit, onVoice: () -> Unit) {
    var latin by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    val letters = (if (latin) LATIN else RUSSIAN) + DIGITS
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        letters.chunked(KEYS_PER_ROW).forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEachIndexed { index, letter ->
                    Key(letter.toString(), if (rowIndex == 0 && index == 0) Modifier.focusRequester(first) else Modifier) { onType(letter.toString()) }
                }
            }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Key("пробел", wide = 2) { onType(" ") }
            Key("⌫", wide = 1) { onErase() }
            Key("стереть", wide = 2) { onClear() }
            Key(if (latin) "РУ" else "EN", wide = 1) { latin = !latin }
            Key("голос", wide = 2, accent = true) { onVoice() }
        }
    }
}

private val KeySize = 36.dp

@Composable
private fun Key(label: String, modifier: Modifier = Modifier, wide: Int = 1, accent: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Card(
        onClick = onClick,
        // A wide key spans whole keys plus the gaps between them, so rows stay aligned.
        modifier = modifier.size(width = KeySize * wide + 4.dp * (wide - 1), height = KeySize),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1.12f),
        colors = CardDefaults.colors(
            containerColor = if (accent) Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.1f),
            contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = OnFocus,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, fontSize = if (label.length > 2) 12.sp else 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/**
 * What an Internet Archive film is, with the button that adds it to the
 * library. Slides in from the right and takes the remote.
 */
@Composable
fun FoundSheet(found: Found?, onClose: () -> Unit) {
    var shown by remember { mutableStateOf(found) }
    if (found != null) shown = found
    BackHandler(enabled = found != null) { onClose() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(
            visible = found != null,
            enter = fadeIn(tween(260)) + slideInHorizontally(tween(260)) { it / 3 },
            exit = fadeOut(tween(220)) + slideOutHorizontally(tween(220)) { it / 3 },
        ) {
            val item = shown ?: return@AnimatedVisibility
            val scope = rememberCoroutineScope()
            // null: not asked yet; otherwise what to tell the viewer about the attempt.
            var outcome by remember(item.id) { mutableStateOf<String?>(null) }
            var busy by remember(item.id) { mutableStateOf(false) }
            val alreadyThere = item.added || outcome == ADDED
            val button = remember { FocusRequester() }
            LaunchedEffect(item.id) { runCatching { button.requestFocus() } }

            Box(
                Modifier.fillMaxHeight().width(500.dp)
                    .background(Brush.horizontalGradient(0f to Color.Transparent, 0.2f to Color.Black.copy(alpha = 0.95f), 1f to Color.Black.copy(alpha = 0.98f)))
                    .padding(start = 124.dp, end = Edge, top = 44.dp, bottom = 30.dp)
            ) {
                Column {
                    AsyncImage(
                        model = item.imageUrl, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(CardShape).background(Surface),
                    )
                    Text("Internet Archive" + if (item.year > 0) "  ·  ${item.year}" else "", color = Dim, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 16.dp))
                    Text(
                        item.title, color = Color.White, fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
                    )
                    if (item.description.isNotEmpty()) {
                        Text(
                            item.description, color = Soft, fontSize = 14.sp, lineHeight = 20.sp,
                            maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    ActionButton(
                        text = when {
                            busy -> "Добавляю…"
                            alreadyThere -> "Уже в библиотеке"
                            else -> "Добавить в библиотеку"
                        },
                        modifier = Modifier.fillMaxWidth().focusRequester(button), primary = true,
                    ) {
                        if (busy || alreadyThere) return@ActionButton onClose()
                        busy = true
                        scope.launch {
                            outcome = try {
                                Library.add(item)
                                ADDED
                            } catch (e: Exception) {
                                "Не удалось добавить: у фильма нет раздачи с надёжным источником или архив не ответил."
                            }
                            busy = false
                        }
                    }
                    val note = when (outcome) {
                        null -> ""
                        ADDED -> "Добавлено. Фильм появится на главной, как только сервер прочитает раздачу."
                        else -> outcome.orEmpty()
                    }
                    Text(note, color = if (outcome == ADDED || outcome == null) Soft else Color(0xFFFF7B72), fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }
}

private const val ADDED = "added"
