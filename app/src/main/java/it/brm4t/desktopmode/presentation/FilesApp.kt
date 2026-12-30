package it.brm4t.desktopmode.presentation

import android.Manifest
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Display
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import it.brm4t.desktopmode.ui.FdcIcons
import it.brm4t.desktopmode.ui.hoverSurface
import it.brm4t.desktopmode.ui.theme.Fdc
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import it.brm4t.desktopmode.plugin.Extensions
import it.brm4t.desktopmode.plugin.FsEntry
import it.brm4t.desktopmode.plugin.PluginFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Tipo di file → app interna che lo apre. */
enum class FileKind {
    IMAGE, MEDIA, TEXT, APK, HTML, PDF, ZIP, TRACK, OTHER;

    companion object {
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
        private val MEDIA_EXT = setOf(
            "mp4", "mkv", "webm", "3gp", "mov", "m4v", "ts",
            "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac",
        )
        private val TEXT_EXT = setOf(
            "txt", "md", "log", "json", "xml", "csv", "tsv", "ini", "conf", "cfg", "yaml", "yml",
            "css", "js", "ts", "kt", "java", "py", "sh", "srt", "vtt", "properties",
        )

        fun of(file: File): FileKind = when (file.extension.lowercase()) {
            in IMAGE_EXT -> IMAGE
            in MEDIA_EXT -> MEDIA
            in TEXT_EXT -> TEXT
            "apk" -> APK
            // Pagine HTML (es. artefatti di Claude): installabili come mini-app.
            "html", "htm" -> HTML
            "pdf" -> PDF
            "zip" -> ZIP
            // Pista di Curva: si aggiunge al gioco.
            "pista" -> TRACK
            else -> OTHER
        }
    }
}

/** Stato del gestore file: cartella aperta. */
class FilesState {
    val root: File = Environment.getExternalStorageDirectory()
    var dir by mutableStateOf(root)
    /** Radice dell'unità in cui si sta navigando: memoria del telefono o chiavetta USB. */
    var volumeRoot by mutableStateOf(root)
    /** Cambia quando i file della cartella cambiano (compressione, estrazione): si rilegge. */
    var version by mutableStateOf(0)

    init {
        // Ordinamento scelto l'ultima volta.
        DesktopSession.loadFilesSort()
    }

    fun canGoUp() = dir != volumeRoot && dir.parentFile != null

    fun goUp() {
        dir.parentFile?.let { dir = it }
    }
}

private val Muted: Color get() = Fdc.Text3

@Composable
fun FilesApp(window: InternalWindow, controller: PresentationController) {
    val state = window.state as FilesState
    val context = LocalContext.current
    val drives = rememberUsbDrives()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var usbMessage by remember { mutableStateOf<String?>(null) }
    val currentDrive = UsbDrives.driveOf(drives, state.dir)
    // Finestra riaperta su una chiavetta (o chiavetta rimossa): ripartiamo dalla memoria.
    LaunchedEffect(drives, state.dir) {
        val onUsb = !state.dir.absolutePath.startsWith(state.root.absolutePath)
        if (onUsb && currentDrive == null) {
            state.dir = state.root
            state.volumeRoot = state.root
        } else if (currentDrive != null) {
            state.volumeRoot = currentDrive.dir
        }
    }
    SideEffect {
        window.title = "File — " + when {
            state.dir == state.volumeRoot -> currentDrive?.label ?: "Memoria"
            else -> state.dir.name
        }
    }

    // I file li legge il plugin Estensioni col suo "Accesso a tutti i file": si concede dalle
    // impostazioni del telefono, ricontrolliamo finché manca.
    val hasAccess = Extensions.files
    LaunchedEffect(hasAccess) {
        while (!Extensions.files) {
            delay(1_500)
            Extensions.refresh()
        }
    }

    Column(Modifier.fillMaxSize().background(Fdc.Bg)) {
        if (!hasAccess) {
            EmptyState(
                FdcIcons.Lock,
                "Serve il permesso \"Accesso a tutti i file\" per Estensioni FDC",
                "Si concede dalle impostazioni, che si aprono sul telefono.",
            ) {
                ToolButton(null, "Concedi accesso", primary = true) { requestFilesAccess(context) }
            }
            return@Column
        }

        // Barra: su di un livello, percorso, ordinamento, Espelli.
        AppToolbar {
            ToolButton(FdcIcons.Up, enabled = state.canGoUp(), description = "Su di un livello") { state.goUp() }
            Spacer(Modifier.width(6.dp))
            Text(
                state.dir.absolutePath.removePrefix(state.volumeRoot.absolutePath).ifBlank { "/" }
                    .let { (currentDrive?.label ?: "Memoria") + it },
                color = Fdc.Text2,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Ordinamento (si ricorda): ricliccando quello attivo si inverte.
            listOf("name" to "Nome", "date" to "Data", "size" to "Dimensione").forEach { (key, label) ->
                val active = DesktopSession.filesSort == key
                Spacer(Modifier.width(4.dp))
                AppChip(
                    label + if (active) (if (DesktopSession.filesSortDesc) " ↓" else " ↑") else "",
                    selected = active,
                ) {
                    // Data e dimensione partono dai più recenti/grandi, il nome dalla A.
                    val desc = if (active) !DesktopSession.filesSortDesc else key != "name"
                    DesktopSession.chooseFilesSort(key, desc)
                }
            }
            currentDrive?.let { drive ->
                Spacer(Modifier.width(4.dp))
                ToolButton(FdcIcons.Eject, "Espelli") {
                    scope.launch {
                        usbMessage = UsbDrives.eject(context, drive)
                    }
                }
            }
        }
        // Scorciatoie alle cartelle comuni.
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val places = listOf(
                "Memoria" to state.root,
                "Download" to File(state.root, Environment.DIRECTORY_DOWNLOADS),
                "DCIM" to File(state.root, Environment.DIRECTORY_DCIM),
                "Immagini" to File(state.root, Environment.DIRECTORY_PICTURES),
                "Video" to File(state.root, Environment.DIRECTORY_MOVIES),
                "Documenti" to File(state.root, Environment.DIRECTORY_DOCUMENTS),
                "Musica" to File(state.root, Environment.DIRECTORY_MUSIC),
            )
            places.forEach { (label, dir) ->
                AppChip(label, selected = state.dir == dir) {
                    if (PluginFs.isDirectory(dir)) {
                        state.volumeRoot = state.root
                        state.dir = dir
                    }
                }
            }
            // Chiavette e dischi USB collegati.
            drives.forEach { drive ->
                AppChip(drive.label, selected = currentDrive == drive, icon = FdcIcons.Usb) {
                    usbMessage = null
                    state.volumeRoot = drive.dir
                    state.dir = drive.dir
                }
            }
        }
        usbMessage?.let {
            Text(it, color = Fdc.Text, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        }

        val sortKey = DesktopSession.filesSort
        val sortDesc = DesktopSession.filesSortDesc
        var entries by remember(state.dir) { mutableStateOf<List<FsEntry>?>(null) }
        LaunchedEffect(state.dir, sortKey, sortDesc, state.version, hasAccess) {
            entries = withContext(Dispatchers.IO) {
                val files = PluginFs.list(state.dir)?.filterNot { it.hidden }.orEmpty()
                val byName = compareBy<FsEntry> { it.file.name.lowercase() }
                val order: Comparator<FsEntry> = when (sortKey) {
                    "date" -> compareBy<FsEntry> { it.lastModified }.then(byName)
                    // Le cartelle non hanno una dimensione: fra loro restano per nome.
                    "size" -> compareBy<FsEntry> { if (it.isDirectory) 0L else it.length }.then(byName)
                    else -> byName
                }
                // Cartelle sempre in cima.
                val (dirs, plain) = files.partition { it.isDirectory }
                val dirOrder = if (sortKey == "size") byName else order
                (if (sortDesc && sortKey != "size") dirs.sortedWith(dirOrder.reversed()) else dirs.sortedWith(dirOrder)) +
                    (if (sortDesc) plain.sortedWith(order.reversed()) else plain.sortedWith(order))
            }
        }
        val list = entries
        // Menu del tasto destro (pressione lunga) su un file: comprimere, estrarre.
        var menu by remember { mutableStateOf<Pair<FsEntry, androidx.compose.ui.geometry.Offset>?>(null) }
        var listOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        fun runZip(label: String, work: suspend () -> String) {
            usbMessage = label
            scope.launch {
                usbMessage = work()
                state.version++
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { listOrigin = it.positionInRoot() },
        ) {
            when {
                list == null -> Text("Caricamento…", color = Muted, modifier = Modifier.padding(16.dp))
                list.isEmpty() -> EmptyState(
                    if (currentDrive != null) FdcIcons.Usb else FdcIcons.Folder,
                    if (currentDrive != null && state.dir == state.volumeRoot) "La chiavetta è vuota" else "Cartella vuota",
                    "Qui si vedranno i file salvati in questa cartella.",
                ) {
                    if (state.canGoUp()) ToolButton(FdcIcons.Up, "Su di un livello") { state.goUp() }
                }
                else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 2.dp)) {
                    items(list, key = { it.file.absolutePath }) { e ->
                        FileRow(
                            e,
                            onLongClick = { anchor -> menu = e to (anchor - listOrigin) },
                        ) {
                            if (e.isDirectory) state.dir = e.file else controller.openFile(e.file)
                        }
                    }
                }
            }
            it.brm4t.desktopmode.ui.ContextMenuLayer(
                anchor = menu?.second,
                actions = menu?.first?.let { e ->
                    val f = e.file
                    buildList {
                        add(it.brm4t.desktopmode.ui.MenuAction("Apri", FdcIcons.Forward) {
                            if (e.isDirectory) state.dir = f else controller.openFile(f)
                        })
                        if (FileKind.of(f) == FileKind.ZIP && !e.isDirectory) {
                            add(it.brm4t.desktopmode.ui.MenuAction("Estrai qui", FdcIcons.Download, separatorBefore = true) {
                                runZip("Estrazione di ${f.name}…") { Zips.extractWithMessage(f).second }
                            })
                        }
                        add(it.brm4t.desktopmode.ui.MenuAction("Comprimi in .zip", FdcIcons.Zip, separatorBefore = FileKind.of(f) != FileKind.ZIP || e.isDirectory) {
                            runZip("Compressione di ${f.name}…") { Zips.compressWithMessage(f) }
                        })
                    }
                }.orEmpty(),
                onDismiss = { menu = null },
            )
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun FileRow(entry: FsEntry, onLongClick: (androidx.compose.ui.geometry.Offset) -> Unit, onClick: () -> Unit) {
    val file = entry.file
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { origin = it.positionInRoot() }
            // Velo al passaggio del mouse, righe arrotondate come negli elenchi dei PC.
            .hoverSurface(source)
            .combinedClickable(
                interactionSource = source,
                indication = null,
                onClick = onClick,
                onLongClick = { onLongClick(origin + androidx.compose.ui.geometry.Offset(160f, 36f)) },
            )
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(fileIcon(file, entry.isDirectory), contentDescription = null, tint = fileIconTint(file, entry.isDirectory), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            file.name,
            color = Fdc.Text,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!entry.isDirectory) {
            Text(formatFileSize(entry.length), color = Muted, fontSize = 11.sp, modifier = Modifier.width(80.dp), textAlign = TextAlign.End)
        }
        Text(
            DateFormat.getDateInstance(DateFormat.SHORT).format(Date(entry.lastModified)),
            color = Muted,
            fontSize = 11.sp,
            modifier = Modifier.width(90.dp),
            textAlign = TextAlign.End,
        )
    }
}


internal fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format("%.1f MB", bytes / 1024f / 1024f)
    else -> String.format("%.1f GB", bytes / 1024f / 1024f / 1024f)
}

/** Gestore file e lettori disponibili: plugin Estensioni collegato con "Accesso a tutti i file". */
@Suppress("UNUSED_PARAMETER")
fun hasFilesAccess(context: Context): Boolean = Extensions.files

/**
 * Apre sul TELEFONO l'impostazione "Accesso a tutti i file" del plugin Estensioni (l'app del
 * Play non chiede quel permesso: i file li legge il plugin per lei).
 */
fun requestFilesAccess(context: Context) {
    val plugin = ExtensionsApi.PLUGIN_PACKAGE
    val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$plugin"))
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$plugin"))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent, options)
    } catch (_: Exception) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$plugin"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                options,
            )
        }
    }
}
