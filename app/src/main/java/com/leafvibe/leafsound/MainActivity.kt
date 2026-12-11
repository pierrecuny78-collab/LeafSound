package com.leafvibe.leafsound

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.ComponentName
import android.content.Intent
import android.app.DownloadManager
import android.os.Environment
import android.webkit.URLUtil
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.media.AudioDeviceCallback
import android.provider.Settings
import android.widget.HorizontalScrollView
import android.widget.TextView
import android.app.Dialog
import android.view.Window
import android.view.KeyEvent
import android.widget.ViewFlipper
import android.view.MotionEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.DownloadListener
import android.webkit.CookieManager
import android.webkit.WebSettings
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.io.File
import java.io.FileOutputStream
import android.util.AtomicFile
import android.media.MediaMetadataRetriever
import android.text.Editable
import android.text.TextWatcher
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray

class MainActivity : Activity() {
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var playerListener: Player.Listener? = null
    private lateinit var tracksBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var searchField: EditText
    private var selectedPlaylistButton: Button? = null
    private var searchQuery = ""
    private var categorySearchQuery = ""
    private lateinit var categorySearchField: EditText
    private var audioManager: AudioManager? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var audioOutputStatus: TextView? = null
    private val tracks = mutableListOf<Uri>()
    private val names = mutableListOf<String>()
    private val favorites = linkedSetOf<String>()
    private val playCounts = linkedMapOf<String, Int>()
    private val lastPlayedAt = linkedMapOf<String, Long>()
    private val audioTags = linkedMapOf<String, JSONObject>()
    private val playlists = linkedMapOf<String, LinkedHashSet<String>>()
    private val categories = linkedMapOf<String, LinkedHashSet<String>>()
    // Genre -> subgenre -> playlists assigned to that subgenre.
    private val playlistTree = linkedMapOf<String, LinkedHashMap<String, LinkedHashSet<String>>>()
    private val categoryIcons = linkedMapOf<String, String>()
    private var activeCategoryName = ""
    private var browserDialog: Dialog? = null
    private var downloadFolderUri: Uri? = null
    private var musicFolderUri: Uri? = null
    @Volatile private var scanningMusicFolder = false
    @Volatile private var indexingMetadata = false
    private var pendingDownload: PendingDownload? = null
    private val downloadExecutor = Executors.newSingleThreadExecutor()
    private var activePlaylistName = "Ma playlist"
    private var playingPlaylistName = ""
    private val playlistFolderUris = linkedMapOf<String, String>()
    private var pendingPlaylistFolderName = ""
    private var pendingAudioPlaylistName = ""
    private var repeatLimit = 0
    private var repeatCount = 0
    private var repeatScope = "none"
    private var lastQueueIndex = -1
    private var currentIndex = -1
    private var pendingExportUri: Uri? = null
    private val sleepTimerHandler = Handler(Looper.getMainLooper())
    private var sleepTimerRunnable: Runnable? = null
    private var filter = FILTER_PLAYLIST
    private val green = LeafColour.OASIS
    private val dark get() = LeafColour.CREAM_DARK

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LeafColour.select(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_THEME, "oasis") ?: "oasis")
        loadLibrary()
        simplifyUntouchedDefaultTree()
        musicFolderUri = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_MUSIC_FOLDER, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (playlists.isEmpty()) playlists["Ma playlist"] = linkedSetOf()
        if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_TREE_INITIALIZED, false)) seedPlaylistTree()
        if (!playlists.containsKey(activePlaylistName)) activePlaylistName = playlists.keys.first()
        saveLibrary()
        requestNotificationPermission()
        buildInterface()
        connectPlaybackService()
    }

    override fun onResume() {
        super.onResume()
        registerAudioDeviceMonitoring()
        scanWatchedMusicFolder()
    }

    override fun onPause() {
        unregisterAudioDeviceMonitoring()
        super.onPause()
    }

    private fun registerAudioDeviceMonitoring() {
        if (audioDeviceCallback != null) return
        audioManager = getSystemService(AUDIO_SERVICE) as? AudioManager
        val manager = audioManager ?: return
        audioDeviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = updateAudioOutputStatus()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = updateAudioOutputStatus()
        }
        manager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        updateAudioOutputStatus()
    }

    private fun unregisterAudioDeviceMonitoring() {
        audioDeviceCallback?.let { callback -> audioManager?.unregisterAudioDeviceCallback(callback) }
        audioDeviceCallback = null
    }

    private fun updateAudioOutputStatus() {
        val manager = audioManager ?: return
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val active = outputs.filter { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)) ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
        val bluetooth = active.filter { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= 31 && (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET || device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        val label = when {
            bluetooth.isNotEmpty() -> "Bluetooth détecté · " + bluetooth.joinToString { it.productName.toString() }
            active.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } -> "Casque filaire détecté"
            active.any { it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE } -> "Audio USB détecté"
            else -> "Sortie téléphone / sortie système"
        }
        audioOutputStatus?.text = "Sorties audio disponibles : $label"
    }

    private fun openAudioOutputSettings() {
        val panelOpened = if (Build.VERSION.SDK_INT >= 29) runCatching {
            startActivity(Intent("com.android.settings.panel.action.MEDIA_OUTPUTS"))
            true
        }.getOrDefault(false) else false
        if (!panelOpened) {
            runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                .onFailure { status.text = "Ouvre les paramètres Bluetooth du téléphone pour choisir un périphérique." }
        }
    }

    private fun connectPlaybackService() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            try {
                controller = future.get()
                playerListener = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        status.text = if (isPlaying) "Lecture en cours" else "Lecture en pause"
                    }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        val p = controller
                        val now = p?.currentMediaItemIndex ?: -1
                        if (repeatScope == "playlist" && now == 0 && lastQueueIndex == (p?.mediaItemCount ?: 0) - 1) {
                            repeatCount++
                            if (repeatLimit > 0 && repeatCount >= repeatLimit) { p?.repeatMode = Player.REPEAT_MODE_OFF; repeatScope = "none"; status.text = "Répétition de la playlist terminée." }
                        } else if (repeatScope == "track" && reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                            repeatCount++
                            if (repeatLimit > 0 && repeatCount >= repeatLimit) { p?.repeatMode = Player.REPEAT_MODE_OFF; repeatScope = "none"; status.text = "Répétition du titre terminée." }
                        }
                        lastQueueIndex = now
                        val artistLabel = mediaItem?.mediaMetadata?.artist?.toString().orEmpty()
                        if (artistLabel.startsWith("LeafSound · Playlist · ")) {
                            playingPlaylistName = artistLabel.removePrefix("LeafSound · Playlist · ")
                            status.text = "Lecture en cours · " + playingPlaylistName
                        }
                        val activeUri = mediaItem?.localConfiguration?.uri
                        currentIndex = activeUri?.let { uri -> tracks.indexOf(uri) }?.takeIf { it >= 0 } ?: now
                        refreshTracks()
                        refreshUniversPage()
                    }
                }
                controller?.addListener(playerListener!!)
                status.text = "Lecteur prêt · " + tracks.size + " titre(s) mémorisé(s)"
                refreshTracks()
            } catch (e: Exception) {
                status.text = "Connexion au lecteur impossible : " + (e.message ?: "erreur")
            }
        }, mainExecutor)
    }

    private lateinit var pageFlipper: ViewFlipper
    private lateinit var universBox: LinearLayout
    private var currentPage = 0
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private val pageTitles = listOf("♫ Musique", "▦ Playlists", "🌐 Sites", "⚙ Gestion")

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 16, 12, 12)
            setBackgroundColor(dark)
        }
        root.addView(TextView(this).apply {
            text = "LeafSound"
            textSize = 27f
            setTextColor(LeafColour.ON_PRIMARY)
            setBackgroundColor(LeafColour.PRIMARY)
            setPadding(14, 12, 14, 12)
            gravity = Gravity.CENTER_VERTICAL
        })
        val subtitle = TextView(this).apply {
            text = "Ta musique. Ta bibliothèque. Ta liberté."
            textSize = 13f
            setTextColor(LeafColour.TEXT)
            setPadding(4, 5, 4, 8)
        }
        root.addView(subtitle)

        pageFlipper = ViewFlipper(this).apply {
            setBackgroundColor(dark)
        }
        pageFlipper.addView(buildMusicPage())
        pageFlipper.addView(buildUniversPage())
        pageFlipper.addView(buildSitesPage())
        pageFlipper.addView(buildManagementPage())
        root.addView(pageFlipper, LinearLayout.LayoutParams(-1, 0, 1f))

        val navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        navigation.addView(actionButton("‹") { showPage(currentPage - 1) }, weightParams())
        pageTitles.forEachIndexed { index, label ->
            navigation.addView(actionButton(label) { showPage(index) }, weightParams())
        }
        navigation.addView(actionButton("›") { showPage(currentPage + 1) }, weightParams())
        navigation.addView(actionButton("♫ En cours") { showPlayingPlaylist() }, weightParams())
        root.addView(navigation)
        status = TextView(this).apply {
            text = "Connexion au lecteur…"
            textSize = 12f
            setTextColor(LeafColour.WALNUT)
            setPadding(4, 6, 4, 0)
        }
        root.addView(status)

        setContentView(root)
        refreshTracks()
        refreshUniversPage()
        showPage(0)
    }

    private fun makePage(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(4, 4, 4, 8)
    }

    private fun addPageHeading(page: LinearLayout, heading: String, description: String) {
        page.addView(TextView(this).apply {
            text = heading
            textSize = 21f
            setTextColor(LeafColour.OASIS)
            setPadding(4, 8, 4, 2)
        })
        page.addView(TextView(this).apply {
            text = description
            textSize = 13f
            setTextColor(LeafColour.WALNUT)
            setPadding(4, 0, 4, 10)
        })
    }

    private fun addScrollable(page: LinearLayout, content: View) {
        val scroll = ScrollView(this)
        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun buildMusicPage(): View {
        val page = makePage()
        addPageHeading(page, "Musique", "Ta playlist sélectionnée et uniquement ses morceaux.")
        val selectedPlaylist = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        selectedPlaylist.addView(TextView(this).apply {
            text = "Playlist :"
            textSize = 15f
            setTextColor(LeafColour.WALNUT)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        selectedPlaylistButton = actionButton("♫ " + activePlaylistName + "  ▾") { chooseActivePlaylist() }
        selectedPlaylist.addView(selectedPlaylistButton, LinearLayout.LayoutParams(0, -2, 1.25f))
        selectedPlaylist.addView(actionButton("⚙") { showMusicSettings() }, LinearLayout.LayoutParams(0, -2, 0.45f))
        page.addView(selectedPlaylist)
        page.addView(actionButton("📚 Bibliothèque · dossiers, ajout et indexation") { showLibraryTools() })
        searchField = EditText(this).apply {
            hint = "Rechercher un titre…"
            setHintTextColor(LeafColour.SAND_BROWN)
            setTextColor(LeafColour.WALNUT)
            textSize = 15f
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim()?.lowercase() ?: ""
                    refreshTracks()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        page.addView(searchField)
        audioOutputStatus = TextView(this).apply {
            text = "Sortie audio : détection en cours…"
            textSize = 12f
            setTextColor(LeafColour.WALNUT)
            setPadding(4, 4, 4, 2)
        }
        page.addView(audioOutputStatus)
        page.addView(actionButton("🎧 Sortie audio / Bluetooth") { openAudioOutputSettings() })
        page.addView(actionButton("Filtrer les morceaux  ▾") { showTrackFilterMenu() })
        val playlistActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        playlistActions.addView(actionButton("📚 Bibliothèque / gérer") { managePlaylistContents(activePlaylistName) }, weightParams())
        playlistActions.addView(actionButton("▶ Lire cette playlist") { playActivePlaylist() }, weightParams())
        page.addView(playlistActions)
        page.addView(actionButton("♫ Voir le contenu de « $activePlaylistName »") { showActivePlaylistContents() })
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        controls.addView(actionButton("⏮") { previous() }, weightParams())
        controls.addView(actionButton("▶ / ❚❚") { togglePlayback() }, weightParams())
        controls.addView(actionButton("⏭") { next() }, weightParams())
        page.addView(controls)
        tracksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addScrollable(page, tracksBox)
        return page
    }

    private fun showLibraryTools() {
        val actions = arrayOf(
            "Choisir / changer le dossier musical SD",
            "Rechercher les nouveaux morceaux",
            "Ajouter des fichiers ponctuellement",
            "Voir les emplacements des titres",
            "Indexer artistes, albums et doublons",
            "Explorer par artiste ou album"
        )
        AlertDialog.Builder(this).setTitle("Bibliothèque musicale").setItems(actions) { _, choice ->
            when (choice) {
                0 -> chooseMusicFolder()
                1 -> scanWatchedMusicFolder(forceMessage = true)
                2 -> chooseAudio()
                3 -> showStorageLocations()
                4 -> indexLibraryMetadata()
                5 -> showArtistAlbumBrowser()
            }
        }.show()
    }

    private fun buildUniversPage(): View {
        val page = makePage()
        addPageHeading(page, "Genres & playlists", "Catégorie → sous-catégorie → playlist.")
        categorySearchField = EditText(this).apply {
            hint = "Rechercher une playlist ou catégorie…"
            setSingleLine(true)
            textSize = 14f
            setTextColor(LeafColour.TEXT)
            setHintTextColor(LeafColour.BORDER)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    categorySearchQuery = s?.toString()?.trim()?.lowercase().orEmpty()
                    refreshUniversPage()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        page.addView(categorySearchField)
        page.addView(actionButton("＋ Créer une catégorie") { createTreeCategory() })
        universBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(universBox, android.view.ViewGroup.LayoutParams(-1, -2)) }
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    private fun refreshUniversPage() {
        if (!::universBox.isInitialized) return
        universBox.removeAllViews()
        val query = categorySearchQuery
        val density = resources.displayMetrics.density
        val visibleCategories = playlistTree.filter { (category, subcategories) ->
            query.isBlank() || category.contains(query, true) ||
                subcategories.any { (sub, list) -> sub.contains(query, true) || list.any { it.contains(query, true) } }
        }
        if (visibleCategories.isEmpty()) {
            universBox.addView(TextView(this).apply {
                text = if (query.isBlank()) "Aucune catégorie. Ajoute ton premier genre musical." else "Aucun résultat pour « $query »."
                setTextColor(LeafColour.WALNUT); setPadding(12, 18, 12, 18)
            })
            return
        }
        visibleCategories.forEach { (category, subcategories) ->
            val categoryCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                setBackgroundColor(LeafColour.SURFACE)
            }
            val categoryHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            categoryHeader.addView(TextView(this).apply {
                text = "♫  $category"; textSize = 18f; setTextColor(LeafColour.PRIMARY)
                setPadding(0, 0, 0, (6 * density).toInt())
            }, LinearLayout.LayoutParams(0, -2, 1f))
            categoryHeader.addView(actionButton("＋") { createTreeSubcategory(category) })
            categoryHeader.addView(actionButton("⋮") { manageTreeCategory(category) })
            categoryCard.addView(categoryHeader)

            if (subcategories.isEmpty()) categoryCard.addView(TextView(this).apply {
                text = "Aucune sous-catégorie"; textSize = 12f; setTextColor(LeafColour.TEXT)
            })
            subcategories.forEach subLoop@{ (subcategory, assignedPlaylists) ->
                val matches = query.isBlank() || category.contains(query, true) ||
                    subcategory.contains(query, true) || assignedPlaylists.any { it.contains(query, true) }
                if (!matches) return@subLoop
                val subRow = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((8 * density).toInt(), (7 * density).toInt(), 0, (7 * density).toInt())
                }
                val subHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                subHeader.addView(TextView(this).apply {
                    text = "▸  $subcategory"; textSize = 15f; setTextColor(LeafColour.WALNUT)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                subHeader.addView(actionButton("＋ Playlist") { createTreePlaylist(category, subcategory) })
                subHeader.addView(actionButton("⋮") { manageTreeSubcategory(category, subcategory) })
                subRow.addView(subHeader)
                val available = assignedPlaylists.filter { playlists.containsKey(it) }
                if (available.isEmpty()) subRow.addView(TextView(this).apply {
                    text = "Aucune playlist ici. Crée-en une avec ＋ Playlist."; textSize = 12f; setTextColor(LeafColour.TEXT)
                })
                available.forEach { playlistName ->
                    val playlistRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    val playlistState = when {
                        playingPlaylistName == playlistName -> "  ▶ EN LECTURE"
                        activePlaylistName == playlistName -> "  ✓ SÉLECTIONNÉE"
                        else -> ""
                    }
                    playlistRow.addView(actionButton("♫  $playlistName$playlistState") {
                        activatePlaylist(playlistName); showActivePlaylistContents()
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    playlistRow.addView(actionButton("📁") { choosePlaylistFolder(playlistName) })
                    playlistRow.addView(actionButton("▶") {
                        activatePlaylist(playlistName); playActivePlaylist(); showPage(0); refreshUniversPage()
                    })
                    subRow.addView(playlistRow)
                }
                categoryCard.addView(subRow)
            }
            universBox.addView(categoryCard, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = (10 * density).toInt()
            })
        }
    }

    private fun seedPlaylistTree() {
        // Keep the starting library intentionally small; users build their own tree as needed.
        listOf("Rap & Hip-Hop", "Électronique", "Pop", "Rock & Metal", "Jazz & Blues", "Autres")
            .forEach { category -> playlistTree[category] = linkedMapOf() }
        saveLibrary()
    }

    private fun simplifyUntouchedDefaultTree() {
        val legacy = linkedMapOf(
            "Rap & Hip-Hop" to listOf("Rap français", "Rap américain", "Trap", "Drill", "Boom Bap", "Phonk"),
            "Électronique" to listOf("House", "Techno", "Trance", "Drum and Bass", "Dubstep", "Ambient"),
            "Pop" to listOf("Pop internationale", "K-Pop", "J-Pop", "Indie Pop", "Synth-Pop"),
            "Rock & Metal" to listOf("Rock classique", "Indie Rock", "Punk", "Hard Rock", "Metal"),
            "Jazz & Blues" to listOf("Jazz classique", "Swing", "Smooth Jazz", "Blues"),
            "Soul, Funk & R&B" to listOf("Soul", "Funk", "Neo Soul", "R&B"),
            "Musiques du monde" to listOf("Afrobeat", "Amapiano", "Musique arabe", "Musique asiatique", "Celtique"),
            "Musiques latines" to listOf("Salsa", "Bachata", "Reggaeton", "Bossa Nova", "Tango"),
            "Reggae & Ska" to listOf("Roots Reggae", "Dub", "Dancehall", "Ska"),
            "Country & Folk" to listOf("Country", "Bluegrass", "Indie Folk", "Celtic Folk"),
            "Classique & Orchestral" to listOf("Baroque", "Romantique", "Opéra", "Symphonique", "Néoclassique"),
            "Disco & Dance" to listOf("Disco", "Eurodance", "Italo Disco", "Nu-Disco"),
            "Relaxation & Ambiance" to listOf("Lo-Fi", "Chillout", "Méditation", "Sommeil", "Nature"),
            "Jeux vidéo & Cinéma" to listOf("OST jeux vidéo", "OST films", "Anime", "Fantasy", "Cinematic"),
            "Religieux & Spirituel" to listOf("Gospel", "Louange", "Nasheed", "Mantras"),
            "Expérimental & Alternatif" to listOf("Trip-Hop", "Shoegaze", "Post-Rock", "Vaporwave", "Noise"),
            "Enfants & Éducatif" to listOf("Comptines", "Berceuses", "Musique éducative"),
            "Instrumental & Acoustique" to listOf("Piano", "Guitare acoustique", "A Cappella", "Instrumental")
        )
        val isUntouchedSeed = playlistTree.keys == legacy.keys &&
            legacy.all { (category, children) ->
                val actual = playlistTree[category] ?: return@all false
                actual.keys == children.toSet() && actual.values.all { it.isEmpty() }
            }
        if (isUntouchedSeed) {
            playlistTree.clear()
            listOf("Rap & Hip-Hop", "Électronique", "Pop", "Rock & Metal", "Jazz & Blues", "Autres")
                .forEach { playlistTree[it] = linkedMapOf() }
            saveLibrary()
        }
    }

    private fun createTreeCategory() {
        val field = EditText(this).apply { hint = "Ex. Rap, Électronique, Jazz…" }
        AlertDialog.Builder(this).setTitle("Nouvelle catégorie musicale").setView(field)
            .setNegativeButton("Annuler", null).setPositiveButton("Créer") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isNotBlank() && !playlistTree.containsKey(name)) {
                    playlistTree[name] = linkedMapOf(); saveLibrary(); refreshUniversPage()
                } else if (name.isNotBlank()) status.text = "Cette catégorie existe déjà."
            }.show()
    }

    private fun createTreeSubcategory(category: String) {
        val field = EditText(this).apply { hint = "Ex. Phonk, Trap, Deep House…" }
        AlertDialog.Builder(this).setTitle("Nouvelle sous-catégorie · $category").setView(field)
            .setNegativeButton("Annuler", null).setPositiveButton("Créer") { _, _ ->
                val name = field.text.toString().trim()
                val subcategories = playlistTree[category] ?: return@setPositiveButton
                if (name.isNotBlank() && !subcategories.containsKey(name)) {
                    subcategories[name] = linkedSetOf()
                    saveLibrary()
                    refreshUniversPage()
                } else if (name.isNotBlank()) status.text = "Cette sous-catégorie existe déjà."
            }.show()
    }

    private fun createTreePlaylist(category: String, subcategory: String) {
        editPlaylistName("Nouvelle playlist · $subcategory", "") { name ->
            if (name.isBlank()) return@editPlaylistName
            if (playlists.containsKey(name)) {
                status.text = "Une playlist porte déjà ce nom. Choisis un nom différent."
                return@editPlaylistName
            }
            playlists[name] = linkedSetOf()
            playlistTree[category]?.getOrPut(subcategory) { linkedSetOf() }?.add(name)
            activePlaylistName = name
            filter = FILTER_PLAYLIST
            saveLibrary()
            refreshTracks()
            refreshUniversPage()
            managePlaylistContents(name)
        }
    }

    private fun managePlaylistContents(name: String) {
        activatePlaylist(name)
        AlertDialog.Builder(this).setTitle("Contenu · $name")
            .setItems(arrayOf(
                "Parcourir toute la bibliothèque et ajouter/retirer des titres",
                "Ajouter des fichiers audio à cette playlist",
                "Choisir / changer le dossier de cette playlist (SD)",
                "Afficher uniquement les titres de cette playlist"
            )) { _, choice ->
                when (choice) {
                    0 -> showLibraryForPlaylist(name)
                    1 -> chooseAudio(name)
                    2 -> choosePlaylistFolder(name)
                    3 -> showActivePlaylistContents()
                }
            }.setNegativeButton("Fermer", null).show()
    }

    private fun showLibraryForPlaylist(name: String) {
        if (!playlists.containsKey(name)) return
        activatePlaylist(name)
        filter = FILTER_ALL
        if (::searchField.isInitialized) searchField.text.clear()
        refreshTracks()
        showPage(0)
        status.text = "Bibliothèque complète · utilise ⋮ sur un morceau pour l'ajouter ou le retirer de « $name »."
    }

    private fun showActivePlaylistContents() {
        filter = FILTER_PLAYLIST
        if (::searchField.isInitialized) searchField.text.clear()
        selectedPlaylistButton?.text = "♫ $activePlaylistName  ▾"
        refreshTracks()
        showPage(0)
        status.text = "Contenu de la playlist sélectionnée · $activePlaylistName"
    }

    private fun choosePlaylistFolder(name: String) {
        if (!playlists.containsKey(name)) return
        activatePlaylist(name)
        pendingPlaylistFolderName = name
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_PLAYLIST_FOLDER)
    }

    private fun scanPlaylistFolder(name: String, folderUri: Uri) {
        downloadExecutor.execute {
            val found = linkedMapOf<String, Pair<Uri, String>>()
            val extensions = setOf("mp3", "m4a", "mp4", "aac", "wav", "flac", "ogg", "opus", "wma", "aiff", "aif", "mid", "midi", "amr", "3gp")
            fun walk(folder: DocumentFile, depth: Int) {
                if (depth > 8 || found.size >= 20000) return
                folder.listFiles().forEach { item ->
                    if (item.isDirectory) walk(item, depth + 1)
                    else if (item.isFile) {
                        val filename = item.name ?: return@forEach
                        val ext = filename.substringAfterLast(".", "").lowercase()
                        if (item.type?.startsWith("audio/") == true || ext in extensions) found[item.uri.toString()] = item.uri to filename
                    }
                }
            }
            val scanError = runCatching { walk(DocumentFile.fromTreeUri(this, folderUri) ?: error("Dossier inaccessible"), 0) }.exceptionOrNull()
            runOnUiThread {
                if (scanError != null) { status.text = "Accès au dossier de la playlist impossible : " + scanError.message; return@runOnUiThread }
                val playlist = playlists.getOrPut(name) { linkedSetOf() }
                var added = 0
                found.values.forEach { (uri, filename) ->
                    if (tracks.none { it.toString() == uri.toString() }) { tracks.add(uri); names.add(filename) }
                    if (playlist.add(uri.toString())) added++
                }
                activePlaylistName = name
                filter = FILTER_PLAYLIST
                selectedPlaylistButton?.text = "♫ $name  ▾"
                saveLibrary(); refreshTracks(); refreshUniversPage()
                status.text = added.toString() + " morceau(x) ajouté(s) à « " + name + " » depuis son dossier. " + playlist.size + " titre(s) dans cette playlist."
            }
        }
    }

    private fun showPlayingPlaylist() {
        val target = playingPlaylistName.takeIf { it.isNotBlank() && playlists.containsKey(it) } ?: activePlaylistName
        if (!playlists.containsKey(target)) return
        activePlaylistName = target
        filter = FILTER_PLAYLIST
        selectedPlaylistButton?.text = "♫ $activePlaylistName  ▾"
        refreshTracks()
        showPage(0)
        status.text = if (playingPlaylistName == target) "Morceaux de la playlist en cours · " + target else "Morceaux de la playlist sélectionnée · " + target
        refreshUniversPage()
    }

    private fun choosePlaylistTracks(name: String) {
        val labels = names.toTypedArray()
        if (labels.isEmpty()) {
            status.text = "Playlist créée. Ajoute d'abord des morceaux à la bibliothèque."
            return
        }
        val selected = linkedSetOf<String>().apply { addAll(playlists[name].orEmpty()) }
        val checked = BooleanArray(tracks.size) { selected.contains(tracks[it].toString()) }
        AlertDialog.Builder(this).setTitle("Ajouter des morceaux · $name")
            .setMultiChoiceItems(labels, checked) { _, index, isChecked ->
                if (isChecked) selected.add(tracks[index].toString())
                else selected.remove(tracks[index].toString())
            }
            .setPositiveButton("Enregistrer") { _, _ ->
                playlists[name] = selected
                activePlaylistName = name
                filter = FILTER_PLAYLIST
                selectedPlaylistButton?.text = "♫ $name  ▾"
                saveLibrary()
                refreshTracks()
                refreshUniversPage()
                status.text = "Playlist « $name » mise à jour."
            }
            .setNegativeButton("Plus tard", null)
            .show()
    }

    private fun manageTreeCategory(category: String) {
        AlertDialog.Builder(this).setTitle(category).setItems(arrayOf("Renommer", "Supprimer")) { _, choice ->
            if (choice == 0) {
                val field = EditText(this).apply { setText(category) }
                AlertDialog.Builder(this).setTitle("Renommer la catégorie").setView(field)
                    .setNegativeButton("Annuler", null).setPositiveButton("Enregistrer") { _, _ ->
                        val newName = field.text.toString().trim()
                        if (newName.isNotBlank() && (newName == category || !playlistTree.containsKey(newName))) {
                            val value = playlistTree.remove(category) ?: linkedMapOf()
                            playlistTree[newName] = value; saveLibrary(); refreshUniversPage()
                        }
                    }.show()
            } else {
                AlertDialog.Builder(this).setMessage("Supprimer cette catégorie et ses associations ? Les playlists restent conservées.")
                    .setNegativeButton("Annuler", null).setPositiveButton("Supprimer") { _, _ ->
                        playlistTree.remove(category); saveLibrary(); refreshUniversPage()
                    }.show()
            }
        }.show()
    }

    private fun manageTreeSubcategory(category: String, subcategory: String) {
        AlertDialog.Builder(this).setTitle(subcategory).setItems(arrayOf("Renommer", "Supprimer")) { _, choice ->
            if (choice == 0) {
                val field = EditText(this).apply { setText(subcategory) }
                AlertDialog.Builder(this).setTitle("Renommer la sous-catégorie").setView(field)
                    .setNegativeButton("Annuler", null).setPositiveButton("Enregistrer") { _, _ ->
                        val newName = field.text.toString().trim()
                        val children = playlistTree[category] ?: return@setPositiveButton
                        if (newName.isNotBlank() && (newName == subcategory || !children.containsKey(newName))) {
                            val value = children.remove(subcategory) ?: linkedSetOf()
                            children[newName] = value; saveLibrary(); refreshUniversPage()
                        }
                    }.show()
            } else {
                AlertDialog.Builder(this).setMessage("Supprimer cette sous-catégorie ? Les playlists ne seront pas supprimées.")
                    .setNegativeButton("Annuler", null).setPositiveButton("Supprimer") { _, _ ->
                        playlistTree[category]?.remove(subcategory); saveLibrary(); refreshUniversPage()
                    }.show()
            }
        }.show()
    }

    private fun activatePlaylist(name: String) {
        if (!playlists.containsKey(name)) return
        activePlaylistName = name
        filter = FILTER_PLAYLIST
        selectedPlaylistButton?.text = "♫ $name  ▾"
        saveLibrary()
        refreshTracks()
        refreshUniversPage()
    }

    private fun buildSitesPage(): View {
        val page = makePage()
        addPageHeading(page, "Sites & services musicaux", "Accède à tes services sans mélanger cette partie avec ta bibliothèque.")
        page.addView(actionButton("🌐 Ouvrir LeafBrowser") { openLeafBrowser() })
        page.addView(actionButton("🎧 LeafSound Connect · catalogue") {
            LeafConnectCatalog.show(this) { url -> openLeafBrowser(url) }
        })
        val info = TextView(this).apply {
            text = "Retrouve ici les sites musicaux, les services de découverte, les ressources audio et les téléchargements autorisés."
            textSize = 14f
            setTextColor(LeafColour.WALNUT)
            setPadding(8, 14, 8, 14)
        }
        page.addView(info)
        return page
    }

    private fun buildManagementPage(): View {
        val page = makePage()
        addPageHeading(page, "Gestion & sauvegardes", "Importe, exporte et protège ta bibliothèque.")
        page.addView(actionButton("Sauvegarder la bibliothèque (JSON)") { exportLibraryJson() })
        page.addView(actionButton("Restaurer une sauvegarde (JSON)") { importLibraryJson() })
        page.addView(actionButton("Exporter les fichiers audio") { chooseAudioExportFolder() })
        page.addView(actionButton("Télécharger un fichier audio autorisé") { downloadAudio() })
        page.addView(actionButton("🎨 Thèmes et apparence") { showThemeSettings() })
        page.addView(actionButton("📁 Emplacements des fichiers") { showStorageLocations() })
        page.addView(actionButton("🎵 Choisir / changer le dossier musical SD") { chooseMusicFolder() })
        page.addView(actionButton("↻ Actualiser les nouveaux sons") { scanWatchedMusicFolder(forceMessage = true) })
        page.addView(actionButton("LeafTracker · statistiques (préparation)") {
            AlertDialog.Builder(this)
                .setTitle("LeafTracker Connect")
                .setMessage("LeafTracker n'est pas encore développé. La collecte et le partage seront ajoutés avec stockage local et autorisation explicite.")
                .setPositiveButton("Compris", null).show()
        })
        return page
    }

    // La navigation entre pages reste volontaire via la barre du bas.
    // Ne pas intercepter les gestes horizontaux : ils appartiennent aux listes et carrousels.

    private fun showPage(index: Int) {
        if (!::pageFlipper.isInitialized) return
        currentPage = index.coerceIn(0, pageFlipper.childCount - 1)
        pageFlipper.displayedChild = currentPage
        if (::status.isInitialized) status.text = pageTitles[currentPage] + "  ·  " + (currentPage + 1) + "/" + pageTitles.size
        if (currentPage == 1) refreshUniversPage()
        if (currentPage == 0 && ::searchField.isInitialized) refreshTracks()
    }

    private fun weightParams() = LinearLayout.LayoutParams(0, -2, 1f).apply {
        setMargins(3, 5, 3, 5)
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            minHeight = (40 * resources.displayMetrics.density).toInt()
            minimumHeight = minHeight
            val pad = (6 * resources.displayMetrics.density).toInt()
            setPadding(pad, 2, pad, 2)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(LeafColour.ON_PRIMARY)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(LeafColour.PRIMARY))
            setOnClickListener { action() }
        }


    private fun showThemeSettings() {
        val ids = LeafColour.themes.keys.toList()
        val current = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_THEME, "oasis")
        val labels = ids.map { id -> LeafColour.themes[id]!!.name + if (id == current) "  ✓" else "" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Thèmes LeafColour")
            .setSingleChoiceItems(labels, ids.indexOf(current)) { dialog, which ->
                val selected = ids[which]
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_THEME, selected).apply()
                LeafColour.select(selected)
                dialog.dismiss()
                recreate()
            }.setNegativeButton("Fermer", null).show()
    }

    private fun storageLabel(uri: Uri): String {
        val display = queryDisplayName(uri)
        val documentId = runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()
        val volume = when {
            uri.authority?.contains("externalstorage", true) == true && documentId?.startsWith("primary:", true) == true -> "Stockage interne"
            uri.authority?.contains("externalstorage", true) == true && documentId?.contains(":") == true -> "Carte SD"
            uri.authority?.contains("media", true) == true -> "Médiathèque Android"
            else -> uri.authority?.substringBefore(".")?.ifBlank { null } ?: "Fournisseur Android"
        }
        val relative = documentId?.substringAfter(":", "")?.takeIf { it.isNotBlank() }
        return if (relative != null) "$volume · $relative" else "$volume · $display"
    }

    private fun showStorageLocations() {
        val lines = tracks.mapIndexed { index, uri -> (index + 1).toString() + ". " + (names.getOrNull(index) ?: queryDisplayName(uri)) + "\n   " + storageLabel(uri) }
        val body = if (lines.isEmpty()) "Aucun fichier audio enregistré." else lines.joinToString("\n\n")
        val view = TextView(this).apply { text = body; textSize = 13f; setTextColor(LeafColour.TEXT); setPadding(18, 12, 18, 12) }
        val scroll = ScrollView(this).apply { addView(view) }
        AlertDialog.Builder(this).setTitle("Emplacements répertoriés · " + tracks.size + " fichier(s)")
            .setView(scroll).setMessage("Android protège les accès par URI. LeafSound conserve ces autorisations ; le chemin exact dépend du fournisseur de fichiers.")
            .setPositiveButton("OK", null).show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    private fun managePlaylists() {
        val options = arrayOf("Créer", "Choisir", "Renommer", "Supprimer")
        AlertDialog.Builder(this).setTitle("Playlists : " + activePlaylistName).setItems(options) { _, which ->
            when (which) {
                0 -> createPlaylist()
                1 -> {
                    val names = playlists.keys.toTypedArray()
                    AlertDialog.Builder(this).setTitle("Choisir").setItems(names) { _, i -> activePlaylistName = names[i]; saveLibrary(); setFilter(FILTER_PLAYLIST) }.show()
                }
                2 -> editPlaylistName("Renommer", activePlaylistName) { name -> if (name.isNotBlank() && (name == activePlaylistName || !playlists.containsKey(name))) { val oldName = activePlaylistName; val data = playlists.remove(oldName) ?: linkedSetOf(); playlists[name] = data; playlistFolderUris.remove(oldName)?.let { playlistFolderUris[name] = it }; activePlaylistName = name; saveLibrary(); refreshTracks() } }
                3 -> if (playlists.size > 1) AlertDialog.Builder(this).setMessage("Supprimer cette playlist ? Les fichiers audio restent intacts.").setNegativeButton("Annuler", null).setPositiveButton("Supprimer") { _, _ -> playlists.remove(activePlaylistName); playlistFolderUris.remove(activePlaylistName); activePlaylistName = playlists.keys.first(); saveLibrary(); refreshTracks() }.show() else status.text = "Il faut conserver une playlist."
            }
        }.setNegativeButton("Fermer", null).show()
    }

    private fun movePlaylist(name: String, direction: Int) {
        val keys = playlists.keys.toMutableList()
        val from = keys.indexOf(name)
        val to = from + direction
        if (from !in keys.indices || to !in keys.indices) return
        val item = keys.removeAt(from)
        keys.add(to, item)
        val reordered = linkedMapOf<String, LinkedHashSet<String>>()
        keys.forEach { key -> reordered[key] = playlists[key] ?: linkedSetOf() }
        playlists.clear()
        playlists.putAll(reordered)
        saveLibrary()
        refreshUniversPage()
    }

    private fun createPlaylist() {
        editPlaylistName("Créer une playlist", "") { name ->
            if (name.isNotBlank() && !playlists.containsKey(name)) {
                playlists[name] = linkedSetOf()
                activePlaylistName = name
                filter = FILTER_PLAYLIST
                saveLibrary()
                refreshTracks()
                refreshUniversPage()
            } else if (name.isNotBlank()) status.text = "Cette playlist existe déjà."
        }
    }

    private fun chooseActivePlaylist() {
        val names = playlists.keys.toTypedArray()
        if (names.isEmpty()) { createPlaylist(); return }
        val labels = names.map { playlistName -> playlistName + "  ·  " + (playlists[playlistName]?.size ?: 0) + " titre(s)" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Choisir la playlist musicale")
            .setSingleChoiceItems(labels, names.indexOf(activePlaylistName)) { dialog, which ->
                activatePlaylist(names[which])
                dialog.dismiss()
            }.setNeutralButton("＋ Nouvelle") { _, _ -> createPlaylist() }
            .setNegativeButton("Fermer", null).show()
    }

    private fun showPlaylistTracks(name: String) {
        val keys = playlists[name].orEmpty()
        val titles = tracks.indices.filter { keys.contains(tracks[it].toString()) }
            .map { names[it] }
        val message = if (titles.isEmpty()) "Cette playlist est vide." else titles.mapIndexed { i, title -> "${i + 1}. $title" }.joinToString("\n")
        AlertDialog.Builder(this).setTitle("$name · ${titles.size} morceau(x)")
            .setMessage(message).setPositiveButton("Sélectionner") { _, _ ->
                activePlaylistName = name
                filter = FILTER_PLAYLIST
                saveLibrary()
                refreshTracks()
                showPage(0)
            }.setNeutralButton("Lire") { _, _ ->
                activePlaylistName = name
                filter = FILTER_PLAYLIST
                saveLibrary()
                refreshTracks()
                playActivePlaylist()
            }
            .setNegativeButton("Fermer", null).show()
    }

    private fun showTrackFilterMenu() {
        val options = arrayOf("Playlist active", "Favoris", "Écoutes récentes", "Recommandés", "Toute la bibliothèque")
        val selected = when (filter) {
            FILTER_PLAYLIST -> 0
            FILTER_FAVORITES -> 1
            FILTER_RECENT -> 2
            FILTER_RECOMMENDED -> 3
            else -> 4
        }
        AlertDialog.Builder(this).setTitle("Afficher les morceaux")
            .setSingleChoiceItems(options, selected) { dialog, which ->
                setFilter(when (which) {
                    0 -> FILTER_PLAYLIST
                    1 -> FILTER_FAVORITES
                    2 -> FILTER_RECENT
                    3 -> FILTER_RECOMMENDED
                    else -> FILTER_ALL
                })
                dialog.dismiss()
            }.setNegativeButton("Fermer", null).show()
    }

    private fun showMusicSettings() {
        val options = arrayOf(
            "Gérer les playlists",
            "Lecture aléatoire",
            "Répétition et nombre de tours",
            "Minuteur de sommeil",
            "Paramètres des notifications",
            "Tri des morceaux",
            "Sauvegarde et export",
            "Thèmes et apparence",
            "Emplacements des fichiers",
            "Sortie audio / Bluetooth"
        )
        AlertDialog.Builder(this).setTitle("Paramètres LeafSound").setItems(options) { _, which ->
            when (which) {
                0 -> managePlaylists()
                1 -> controller?.let { p -> p.shuffleModeEnabled = !p.shuffleModeEnabled; status.text = "Aléatoire : " + if (p.shuffleModeEnabled) "activé" else "désactivé" }
                2 -> chooseRepeat()
                3 -> chooseSleepTimer()
                4 -> showNotificationSettings()
                5 -> showSortSettings()
                6 -> showPage(3)
                7 -> showThemeSettings()
                8 -> showStorageLocations()
                9 -> openAudioOutputSettings()
            }
        }.show()
    }

    private fun showNotificationSettings() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 8, 20, 8) }
        content.addView(android.widget.CheckBox(this).apply {
            text = "Afficher la playlist dans la notification"
            isChecked = prefs.getBoolean("notification_show_playlist", true)
            setTextColor(LeafColour.WALNUT)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("notification_show_playlist", checked).apply() }
        })
        content.addView(TextView(this).apply {
            text = "COMMANDES MULTIMÉDIAS"
            textSize = 12f; setTextColor(LeafColour.PRIMARY); setPadding(0, 12, 0, 4)
        })
        content.addView(TextView(this).apply {
            text = "• Précédent, lecture/pause et suivant dans les notifications et sur l'écran verrouillé.\n" +
                "• Playlist suivante et aléatoire dans les commandes supplémentaires compatibles.\n" +
                "• Les boutons des écouteurs Bluetooth et autres commandes multimédias pilotent le même lecteur.\n" +
                "• Toucher la notification rouvre LeafSound."
            textSize = 13f; setTextColor(LeafColour.WALNUT)
        })
        content.addView(actionButton("Notifications Android") {
            runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
                .onFailure { openAppSystemSettings() }
        })
        content.addView(actionButton("Réglages batterie / arrière-plan") { openBatterySettings() })
        content.addView(actionButton("Choisir la sortie Bluetooth") { openAudioOutputSettings() })
        content.addView(TextView(this).apply {
            text = "Android/Samsung peut limiter une application en veille profonde ou en économie d'énergie. Autorise LeafSound dans les réglages de batterie pour une lecture plus fiable. Les annonces vocales de Maps/Waze peuvent momentanément baisser le volume : c'est la gestion audio normale d'Android."
            textSize = 12f; setTextColor(LeafColour.TEXT); setPadding(0, 12, 0, 4)
        })
        AlertDialog.Builder(this).setTitle("Notifications & arrière-plan").setView(content).setPositiveButton("Terminé", null).show()
    }

    private fun openAppSystemSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .onFailure { status.text = "Ouvre les paramètres Android de LeafSound." }
    }

    private fun openBatterySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            .onFailure { openAppSystemSettings() }
    }

    private fun showSortSettings() {
        val choices = arrayOf("Nom A → Z", "Nom Z → A", "Ordre d'ajout")
        AlertDialog.Builder(this).setTitle("Ordre d'affichage")
            .setItems(choices) { _, which ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("track_sort", which).apply()
                refreshTracks()
            }.show()
    }

    private fun editPlaylistName(title: String, initial: String, done: (String) -> Unit) {
        val field = EditText(this).apply { setText(initial); hint = "Nom" }
        AlertDialog.Builder(this).setTitle(title).setView(field).setNegativeButton("Annuler", null).setPositiveButton("OK") { _, _ -> done(field.text.toString().trim()) }.show()
    }

    private fun playActivePlaylist() {
        // Selecting or starting a playlist always returns the library view to that playlist only.
        filter = FILTER_PLAYLIST
        refreshTracks()
        val ids = tracks.indices.filter { playlists[activePlaylistName]?.contains(tracks[it].toString()) == true }
        if (ids.isEmpty()) { status.text = "Playlist vide."; return }
        val p = controller ?: return
        val playlistLabel = if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("notification_show_playlist", true)) "LeafSound · Playlist · " + activePlaylistName else "LeafSound"
        val items = ids.map { i -> MediaItem.Builder().setUri(tracks[i]).setMediaMetadata(MediaMetadata.Builder().setTitle(names[i]).setArtist(playlistLabel).build()).build() }
        playingPlaylistName = activePlaylistName
        p.setMediaItems(items, 0, 0L); p.prepare(); p.play(); currentIndex = ids.first(); lastQueueIndex = 0
        status.text = "Lecture : " + activePlaylistName
        refreshUniversPage()
    }

    private fun chooseSleepTimer() {
        val choices = arrayOf("5 minutes", "10 minutes", "15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes", "Désactiver")
        AlertDialog.Builder(this).setTitle("Minuteur de sommeil").setItems(choices) { _, which ->
            sleepTimerRunnable?.let { sleepTimerHandler.removeCallbacks(it) }
            sleepTimerRunnable = null
            if (which == choices.lastIndex) {
                status.text = "Minuteur désactivé."
            } else {
                val minutes = listOf(5, 10, 15, 30, 45, 60, 90)[which]
                val task = Runnable {
                    controller?.pause()
                    status.text = "Minuteur terminé · lecture mise en pause."
                    sleepTimerRunnable = null
                }
                sleepTimerRunnable = task
                sleepTimerHandler.postDelayed(task, minutes * 60_000L)
                status.text = "Arrêt automatique dans $minutes min."
            }
        }.setNegativeButton("Fermer", null).show()
    }

    private fun chooseRepeat() {
        AlertDialog.Builder(this).setTitle("Répéter").setItems(arrayOf("Ce titre", "La playlist active")) { _, scope ->
            val choices = arrayOf("Désactivé", "1×", "2×", "3×", "4×", "5×", "∞")
            AlertDialog.Builder(this).setTitle("Nombre de répétitions").setItems(choices) { _, n ->
                val p = controller ?: return@setItems
                if (scope == 1) playActivePlaylist()
                repeatLimit = when (n) { 0 -> 0; 6 -> -1; else -> n }
                repeatCount = 0
                repeatScope = if (repeatLimit == 0) "none" else if (scope == 0) "track" else "playlist"
                p.repeatMode = when { repeatLimit == 0 -> Player.REPEAT_MODE_OFF; scope == 0 -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_ALL }
                status.text = if (repeatLimit == 0) "Répétition désactivée" else "Répétition activée : " + (if (repeatLimit < 0) "infinie" else repeatLimit.toString() + " fois")
            }.show()
        }.setNegativeButton("Annuler", null).show()
    }


    // A "univers" is a broad, user-created music space (Rock, Chill, Road, Jazz…).
    // Playlists remain separate, named listening sequences.
    private fun manageCategories() {
        val actions = arrayOf("Créer un univers", "Parcourir les univers", "Renommer l'univers actif", "Supprimer l'univers actif", "Affecter des morceaux")
        AlertDialog.Builder(this).setTitle("Univers musicaux").setItems(actions) { _, choice ->
            when (choice) {
                0 -> editCategory("Créer un univers", "", "🎵") { name, emoji ->
                    if (name.isNotBlank() && !categories.containsKey(name)) {
                        categories[name] = linkedSetOf(); categoryIcons[name] = emoji.ifBlank { "🎵" }; activeCategoryName = name
                        saveLibrary(); refreshTracks()
                    }
                }
                1 -> {
                    val all = categories.keys.toTypedArray()
                    if (all.isEmpty()) status.text = "Crée ton premier univers musical."
                    else AlertDialog.Builder(this).setTitle("Choisir un univers").setItems(all) { _, i ->
                        activeCategoryName = all[i]; filter = CATEGORY_PREFIX + activeCategoryName; refreshTracks()
                    }.show()
                }
                2 -> if (activeCategoryName.isNotBlank()) editCategory("Renommer", activeCategoryName, "🎵") { name, _ ->
                    if (name.isNotBlank() && (name == activeCategoryName || !categories.containsKey(name))) {
                        val values = categories.remove(activeCategoryName) ?: linkedSetOf()
                        val categoryEmoji = categoryIcons.remove(activeCategoryName) ?: "🎵"
                        categories[name] = values; categoryIcons[name] = categoryEmoji; activeCategoryName = name
                        if (filter.startsWith(CATEGORY_PREFIX)) filter = CATEGORY_PREFIX + name
                        saveLibrary(); refreshTracks()
                    }
                }
                3 -> if (activeCategoryName.isNotBlank()) AlertDialog.Builder(this)
                    .setMessage("Supprimer cet univers ? Les morceaux et playlists restent conservés.")
                    .setNegativeButton("Annuler", null).setPositiveButton("Supprimer") { _, _ ->
                        categories.remove(activeCategoryName); categoryIcons.remove(activeCategoryName); activeCategoryName = categories.keys.firstOrNull().orEmpty()
                        if (filter.startsWith(CATEGORY_PREFIX)) filter = FILTER_ALL
                        saveLibrary(); refreshTracks()
                    }.show()
                4 -> if (activeCategoryName.isNotBlank()) chooseCategoryTracks(activeCategoryName)
            }
        }.setNegativeButton("Fermer", null).show()
    }

    private fun editCategory(title: String, initial: String, emoji: String, done: (String, String) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 6, 18, 0) }
        val name = EditText(this).apply { hint = "Nom : Rock, Chill, Voiture…"; setText(initial) }
        val icon = EditText(this).apply { hint = "Emoji"; setText(emoji); setSingleLine(true) }
        box.addView(name); box.addView(icon)
        AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("Annuler", null)
            .setPositiveButton("Enregistrer") { _, _ -> done(name.text.toString().trim(), icon.text.toString().trim()) }.show()
    }

    private fun chooseCategoryTracks(category: String) {
        val labels = names.toTypedArray()
        if (labels.isEmpty()) { status.text = "Ajoute d'abord des morceaux."; return }
        val checked = BooleanArray(tracks.size) { categories[category]?.contains(tracks[it].toString()) == true }
        AlertDialog.Builder(this).setTitle("Morceaux · $category")
            .setMultiChoiceItems(labels, checked) { _, i, isChecked ->
                val set = categories.getOrPut(category) { linkedSetOf() }
                if (isChecked) set.add(tracks[i].toString()) else set.remove(tracks[i].toString())
            }.setPositiveButton("Enregistrer") { _, _ -> saveLibrary(); refreshTracks() }
            .setNegativeButton("Annuler", null).show()
    }

    private fun assignTrackToCategory(index: Int) {
        if (categories.isEmpty()) { manageCategories(); return }
        val labels = categories.keys.toTypedArray()
        val checked = BooleanArray(labels.size) { categories[labels[it]]?.contains(tracks[index].toString()) == true }
        AlertDialog.Builder(this).setTitle("Univers de « ${names[index]} »")
            .setMultiChoiceItems(labels, checked) { _, i, yes ->
                val set = categories.getOrPut(labels[i]) { linkedSetOf() }
                if (yes) set.add(tracks[index].toString()) else set.remove(tracks[index].toString())
            }.setPositiveButton("Enregistrer") { _, _ -> saveLibrary(); refreshTracks() }
            .setNegativeButton("Annuler", null).show()
    }

    private fun playCategory(category: String) {
        val indexes = tracks.indices.filter { categories[category]?.contains(tracks[it].toString()) == true }
        if (indexes.isEmpty()) { status.text = "L'univers « $category » est vide."; return }
        val p = controller ?: return
        val queue = indexes.map { i ->
            MediaItem.Builder().setUri(tracks[i]).setMediaMetadata(
                MediaMetadata.Builder().setTitle(names[i]).setArtist("LeafSound · Univers · $category").build()
            ).build()
        }
        p.setMediaItems(queue, 0, 0L); p.prepare(); p.play()
        currentIndex = indexes.first(); lastQueueIndex = 0; activeCategoryName = category
        saveLibrary()
        status.text = "Lecture de l'univers : $category"
    }

    private fun openLeafBrowser(initialUrl: String? = null) {
        val dialog = Dialog(this)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(LeafColour.CREAM_DARK) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(6, 6, 6, 6); setBackgroundColor(LeafColour.OASIS) }
        val address = EditText(this).apply {
            hint = "Adresse du site légal (HTTPS)"
            setSingleLine(true); textSize = 13f
            setTextColor(LeafColour.WALNUT); setHintTextColor(LeafColour.SAND_BROWN)
            setBackgroundColor(LeafColour.CREAM_DARK)
        }
        lateinit var browser: WebView
        val open = actionButton("OK") {
            var url = address.text.toString().trim()
            if (url.isNotBlank()) {
                if (!url.contains("://")) url = "https://$url"
                val parsed = Uri.parse(url)
                if (parsed.scheme == "https" && !parsed.host.isNullOrBlank()) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAST_WEB, url).apply()
                    browser.loadUrl(url)
                } else status.text = "Adresse refusée : LeafBrowser utilise HTTPS."
            }
        }
        bar.addView(address, LinearLayout.LayoutParams(0, -2, 1f)); bar.addView(open)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(actionButton("‹ Retour") { if (browser.canGoBack()) browser.goBack() }, weightParams())
        controls.addView(actionButton("☆ Favori") { saveBrowserBookmark(browser) }, weightParams())
        controls.addView(actionButton("Sites") { showBrowserBookmarks(browser) }, weightParams())
        controls.addView(actionButton("SD") { chooseDownloadFolder() }, weightParams())
        browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!url.isNullOrBlank()) address.setText(url)
                }
            }
            webChromeClient = WebChromeClient()
            var startX = 0f
            var startY = 0f
            setOnTouchListener { _, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> { startX = event.x; startY = event.y; false }
                    android.view.MotionEvent.ACTION_UP -> {
                        val edge = 24 * resources.displayMetrics.density
                        val dx = event.x - startX
                        val dy = kotlin.math.abs(event.y - startY)
                        if (startX <= edge && dx > 100 * resources.displayMetrics.density &&
                            dy < 70 * resources.displayMetrics.density && canGoBack()) {
                            goBack(); true
                        } else false
                    }
                    else -> false
                }
            }
            setDownloadListener(DownloadListener { url, agent, disposition, mime, _ ->
                val uri = Uri.parse(url)
                if (uri.scheme == "https") {
                    pendingDownload = PendingDownload(url, agent, disposition, mime, browser.url)
                    if (downloadFolderUri == null) chooseDownloadFolder() else savePendingDownload()
                } else status.text = "Téléchargement bloqué : lien non HTTPS."
            })
        }
        page.addView(bar)
        page.addView(actionButton("↩ Retour à LeafSound") { dialog.dismiss() }, LinearLayout.LayoutParams(-1, -2))
        page.addView(controls)
        page.addView(TextView(this).apply {
            text = "Téléchargement : utilise le bouton du site, puis choisis ton dossier SD si LeafSound le demande."
            textSize = 12f
            setTextColor(LeafColour.TEXT)
            setPadding(10, 5, 10, 5)
        })
        page.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(page)
        dialog.setOnKeyListener { _, key, event ->
            if (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && browser.canGoBack()) {
                browser.goBack(); true
            } else false
        }
        dialog.setOnDismissListener { browser.destroy(); browserDialog = null }
        browserDialog = dialog
        dialog.show(); dialog.window?.setLayout(-1, -1)
        val last = initialUrl ?: getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_WEB, null)
        if (!last.isNullOrBlank() && last.startsWith("https://")) { address.setText(last); browser.loadUrl(last) }
    }


    private fun saveBrowserBookmark(browser: WebView) {
        val url = browser.url ?: return
        if (!url.startsWith("https://")) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val array = runCatching { JSONArray(prefs.getString(KEY_BOOKMARKS, "[]")) }.getOrElse { JSONArray() }
        for (i in 0 until array.length()) if (array.optJSONObject(i)?.optString("url") == url) {
            status.text = "Site déjà enregistré."; return
        }
        array.put(JSONObject().put("title", browser.title ?: Uri.parse(url).host).put("url", url))
        prefs.edit().putString(KEY_BOOKMARKS, array.toString()).apply()
        status.text = "Site ajouté aux favoris LeafBrowser."
    }

    private fun showBrowserBookmarks(browser: WebView) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val array = runCatching { JSONArray(prefs.getString(KEY_BOOKMARKS, "[]")) }.getOrElse { JSONArray() }
        if (array.length() == 0) { status.text = "Aucun site enregistré pour le moment."; return }
        val labels = Array(array.length()) { i ->
            val item = array.optJSONObject(i) ?: JSONObject()
            item.optString("title", item.optString("url"))
        }
        AlertDialog.Builder(this).setTitle("Mes sites enregistrés")
            .setItems(labels) { _, index ->
                val url = array.optJSONObject(index)?.optString("url").orEmpty()
                if (url.startsWith("https://")) browser.loadUrl(url)
            }.setNeutralButton("Gérer") { _, _ ->
                val options = Array(array.length()) { i -> labels[i] + " · supprimer" }
                AlertDialog.Builder(this).setTitle("Supprimer un raccourci")
                    .setItems(options) { _, index ->
                        val rebuilt = JSONArray()
                        for (i in 0 until array.length()) if (i != index) rebuilt.put(array.get(i))
                        prefs.edit().putString(KEY_BOOKMARKS, rebuilt.toString()).apply()
                    }.show()
            }.setNegativeButton("Fermer", null).show()
    }

    private fun chooseDownloadFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_DOWNLOAD_FOLDER)
    }

    private fun savePendingDownload() {
        val task = pendingDownload ?: return
        val folderUri = downloadFolderUri ?: return
        downloadExecutor.execute {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(task.url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true; connectTimeout = 15000; readTimeout = 30000
                    setRequestProperty("User-Agent", task.userAgent)
                    task.referer?.let { setRequestProperty("Referer", it) }
                    CookieManager.getInstance().getCookie(task.url)?.let { setRequestProperty("Cookie", it) }
                }
                connection.connect()
                require(connection.url.protocol == "https") { "Redirection non sécurisée refusée." }
                require(connection.responseCode in 200..299) { "Réponse HTTP ${connection.responseCode}" }
                val filename = URLUtil.guessFileName(task.url, task.disposition, task.mime)
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "audio-download" }
                val folder = DocumentFile.fromTreeUri(this, folderUri) ?: error("Dossier SD inaccessible")
                val file = folder.createFile(task.mime ?: "application/octet-stream", filename) ?: error("Création impossible")
                contentResolver.openOutputStream(file.uri, "w").use { output ->
                    requireNotNull(output) { "Écriture impossible" }
                    connection.inputStream.use { input -> input.copyTo(output) }
                }
                runOnUiThread {
                    val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "aiff", "mid", "midi")
                    val isAudio = task.mime?.startsWith("audio/") == true || filename.substringAfterLast(".", "").lowercase() in audioExtensions
                    if (isAudio && !tracks.contains(file.uri)) { tracks.add(file.uri); names.add(filename); saveLibrary(); refreshTracks() }
                    status.text = if (isAudio) "Audio enregistré sur la SD et ajouté à LeafSound : $filename" else "Fichier enregistré sur la SD : $filename"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Téléchargement impossible : ${e.message ?: "erreur"}" }
            } finally { connection?.disconnect(); pendingDownload = null }
        }
    }

    private data class PendingDownload(val url: String, val userAgent: String, val disposition: String?, val mime: String?, val referer: String?)

    private fun exportLibraryJson() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "LeafSound-sauvegarde.json")
        }
        startActivityForResult(intent, REQUEST_EXPORT_JSON)
    }

    private fun importLibraryJson() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        startActivityForResult(intent, REQUEST_IMPORT_JSON)
    }

    private fun buildBackupJson(): JSONObject {
        val root = JSONObject()
        root.put("format", "LeafSoundBackup")
        root.put("schemaVersion", 1)
        root.put("appVersion", "0.15.0")
        root.put("exportedAt", System.currentTimeMillis())
        val items = JSONArray()
        tracks.forEachIndexed { index, uri ->
            items.put(JSONObject().put("uri", uri.toString()).put("name", names.getOrNull(index) ?: queryDisplayName(uri)))
        }
        root.put("tracks", items)
        val tagIndex = JSONObject()
        audioTags.forEach { (key, tags) -> tagIndex.put(key, tags) }
        root.put("audioMetadataCache", tagIndex)
        root.put("playCounts", JSONObject().apply { playCounts.forEach { (key, value) -> put(key, value) } })
        root.put("lastPlayedAt", JSONObject().apply { lastPlayedAt.forEach { (key, value) -> put(key, value) } })
        root.put("favorites", JSONArray(favorites))
        val lists = JSONObject()
        playlists.forEach { (name, values) -> lists.put(name, JSONArray(values)) }
        root.put("playlists", lists)
        root.put("activePlaylist", activePlaylistName)
        root.put("theme", getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_THEME, "oasis"))
        val categoryJson = JSONObject()
        categories.forEach { (name, values) -> categoryJson.put(name, JSONArray(values)) }
        root.put("categories", categoryJson)
        val treeJson = JSONObject()
        playlistTree.forEach { (category, subcategories) ->
            val subJson = JSONObject()
            subcategories.forEach { (subcategory, assigned) -> subJson.put(subcategory, JSONArray(assigned)) }
            treeJson.put(category, subJson)
        }
        root.put("playlistTree", treeJson)
        root.put("categoryOrder", JSONArray(categories.keys))
        val categoryEmojiJson = JSONObject()
        categoryIcons.forEach { (name, emoji) -> categoryEmojiJson.put(name, emoji) }
        root.put("categoryIcons", categoryEmojiJson)
        root.put("activeCategory", activeCategoryName)
        root.put("connectServices", LeafConnectCatalog.export(this))
        return root
    }

    private fun writeLibraryJson(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(buildBackupJson().toString(2))
            } ?: throw IllegalStateException("Impossible d'ouvrir le fichier de destination")
            status.text = "Sauvegarde JSON exportée. Les fichiers audio sont exportés séparément."
            Toast.makeText(this, "Sauvegarde LeafSound créée", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            status.text = "Échec de l'export JSON : " + (e.message ?: "erreur")
        }
    }

    private fun readLibraryJson(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("Fichier illisible")
            val root = JSONObject(raw)
            require(root.optString("format") == "LeafSoundBackup") { "Ce fichier n'est pas une sauvegarde LeafSound." }
            require(root.optInt("schemaVersion", 0) == 1) { "Version de sauvegarde non prise en charge." }
            var added = 0
            val importedKeys = linkedMapOf<String, String>()
            val array = root.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val value = item.optString("uri")
                if (value.isBlank()) continue
                val trackUri = Uri.parse(value)
                try {
                    contentResolver.openFileDescriptor(trackUri, "r")?.close()
                    if (!tracks.contains(trackUri)) {
                        tracks.add(trackUri)
                        names.add(item.optString("name").ifBlank { queryDisplayName(trackUri) })
                        added++
                    }
                    importedKeys[value] = value
                } catch (_: Exception) {
                    // SAF permissions are device-specific; inaccessible audio is not silently added.
                }
            }
            val importedFavorites = root.optJSONArray("favorites") ?: JSONArray()
            for (i in 0 until importedFavorites.length()) {
                val key = importedFavorites.optString(i)
                if (importedKeys.containsKey(key)) favorites.add(key)
            }
            val importedLists = root.optJSONObject("playlists") ?: JSONObject()
            val keys = importedLists.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val values = importedLists.optJSONArray(name) ?: JSONArray()
                val destination = playlists.getOrPut(name) { linkedSetOf() }
                for (i in 0 until values.length()) {
                    val key = values.optString(i)
                    if (importedKeys.containsKey(key)) destination.add(key)
                }
            }
            val importedTree = root.optJSONObject("playlistTree")
            if (importedTree != null) importedTree.keys().forEach { category ->
                val subJson = importedTree.optJSONObject(category) ?: JSONObject()
                val destination = playlistTree.getOrPut(category) { linkedMapOf() }
                subJson.keys().forEach { subcategory ->
                    val assigned = destination.getOrPut(subcategory) { linkedSetOf() }
                    val values = subJson.optJSONArray(subcategory) ?: JSONArray()
                    for (j in 0 until values.length()) {
                        val playlistName = values.optString(j)
                        if (playlists.containsKey(playlistName)) assigned.add(playlistName)
                    }
                }
            }
            val importedCategories = root.optJSONObject("categories") ?: JSONObject()
            importedCategories.keys().forEach { category ->
                val values = importedCategories.optJSONArray(category) ?: JSONArray()
                val destination = categories.getOrPut(category) { linkedSetOf() }
                for (i in 0 until values.length()) {
                    val key = values.optString(i)
                    if (importedKeys.containsKey(key)) destination.add(key)
                }
            }
            val importedOrder = root.optJSONArray("categoryOrder") ?: JSONArray()
            val orderedCategoryNames = (0 until importedOrder.length()).map { importedOrder.optString(it) }
            val importedIcons = root.optJSONObject("categoryIcons") ?: JSONObject()
            orderedCategoryNames.forEach { name -> if (categories.containsKey(name)) categories[name] = categories.remove(name) ?: linkedSetOf() }
            importedIcons.keys().forEach { name -> categoryIcons[name] = importedIcons.optString(name, "🎵") }
            val importedActiveCategory = root.optString("activeCategory")
            if (categories.containsKey(importedActiveCategory)) activeCategoryName = importedActiveCategory
            root.optJSONObject("playCounts")?.let { counts ->
                counts.keys().forEach { oldKey -> importedKeys[oldKey]?.let { playCounts[it] = counts.optInt(oldKey, 0) } }
            }
            root.optJSONObject("lastPlayedAt")?.let { recent ->
                recent.keys().forEach { oldKey -> importedKeys[oldKey]?.let { lastPlayedAt[it] = recent.optLong(oldKey, 0L) } }
            }
            root.optJSONObject("audioMetadataCache")?.let { tags ->
                tags.keys().forEach { oldKey -> importedKeys[oldKey]?.let { audioTags[it] = tags.optJSONObject(oldKey) ?: JSONObject() } }
            }
            root.optJSONArray("connectServices")?.let { LeafConnectCatalog.restore(this, it) }
            val requestedActive = root.optString("activePlaylist")
            if (playlists.containsKey(requestedActive)) activePlaylistName = requestedActive
            val importedTheme = root.optString("theme")
            if (importedTheme.isNotBlank()) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_THEME, importedTheme).apply()
                LeafColour.select(importedTheme)
            }
            saveLibrary()
            refreshTracks()
            status.text = "Import JSON terminé : $added fichier(s) audio retrouvé(s). Les URI protégées par Android doivent être réautorisées si elles viennent d'un autre appareil."
        } catch (e: Exception) {
            status.text = "Import JSON impossible : " + (e.message ?: "fichier invalide")
        }
    }

    private fun chooseAudioExportFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, REQUEST_EXPORT_AUDIO_FOLDER)
    }

    private fun exportAudioToFolder(treeUri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val folder = DocumentFile.fromTreeUri(this, treeUri) ?: throw IllegalStateException("Dossier inaccessible")
            var copied = 0
            var failed = 0
            tracks.forEachIndexed { index, source ->
                try {
                    val display = names.getOrNull(index) ?: "audio-$index"
                    val safeName = display.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "audio-$index" }
                    val mime = contentResolver.getType(source) ?: "audio/mpeg"
                    val target = folder.createFile(mime, safeName) ?: throw IllegalStateException("Création impossible")
                    contentResolver.openInputStream(source).use { input ->
                        requireNotNull(input) { "Lecture impossible" }
                        contentResolver.openOutputStream(target.uri, "w").use { output ->
                            requireNotNull(output) { "Écriture impossible" }
                            input.copyTo(output)
                        }
                    }
                    copied++
                } catch (_: Exception) { failed++ }
            }
            status.text = "Export audio terminé : $copied copié(s), $failed échec(s). Les originaux sont conservés."
        } catch (e: Exception) {
            status.text = "Export audio impossible : " + (e.message ?: "erreur")
        }
    }

    private fun downloadAudio() {
        val field = EditText(this).apply {
            hint = "https://…/musique.mp3"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this).setTitle("Télécharger un fichier audio autorisé")
            .setMessage("Indique un lien direct vers un fichier audio que tu as le droit de télécharger. Les flux Spotify/Deezer et contenus protégés ne sont pas pris en charge.")
            .setView(field).setNegativeButton("Annuler", null)
            .setPositiveButton("Télécharger") { _, _ ->
                val link = field.text.toString().trim()
                try {
                    val uri = Uri.parse(link)
                    require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "Utilise un lien HTTPS direct." }
                    val request = DownloadManager.Request(uri)
                        .setTitle(URLUtil.guessFileName(link, null, null))
                        .setDescription("Téléchargement LeafSound")
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_MUSIC, "LeafSound/" + URLUtil.guessFileName(link, null, null))
                        .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                    val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                    manager.enqueue(request)
                    status.text = "Téléchargement lancé. Le fichier sera dans Musique/LeafSound."
                } catch (e: Exception) {
                    status.text = "Téléchargement refusé : " + (e.message ?: "lien invalide")
                }
            }.show()
    }

    private fun chooseMusicFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_MUSIC_FOLDER)
    }

    private fun scanWatchedMusicFolder(forceMessage: Boolean = false) {
        val rootUri = musicFolderUri ?: return
        if (scanningMusicFolder) return
        scanningMusicFolder = true
        downloadExecutor.execute {
            val found = linkedMapOf<String, Pair<Uri, String>>()
            val extensions = setOf("mp3", "m4a", "mp4", "aac", "wav", "flac", "ogg", "opus", "wma", "aiff", "aif", "mid", "midi", "amr", "3gp")
            fun walk(folder: DocumentFile, depth: Int) {
                if (depth > 8 || found.size >= 20000) return
                folder.listFiles().forEach { item ->
                    if (item.isDirectory) walk(item, depth + 1)
                    else if (item.isFile) {
                        val name = item.name ?: return@forEach
                        val extension = name.substringAfterLast(".", "").lowercase()
                        if (item.type?.startsWith("audio/") == true || extension in extensions)
                            found[item.uri.toString()] = item.uri to name
                    }
                }
            }
            try {
                val root = DocumentFile.fromTreeUri(this, rootUri) ?: error("Dossier SD inaccessible")
                walk(root, 0)
                runOnUiThread {
                    var added = 0
                    found.values.forEach { (uri, name) ->
                        if (!tracks.contains(uri)) {
                            tracks.add(uri)
                            names.add(name)
                            added++
                        }
                    }
                    if (added > 0) {
                        saveLibrary()
                        refreshTracks()
                        refreshUniversPage()
                    }
                    if (forceMessage || added > 0) {
                        status.text = if (added > 0) "$added nouveau(x) son(s) ajouté(s) à la bibliothèque générale · aucun fichier copié · ajoute-les ensuite aux playlists souhaitées."
                            else "Dossier musical vérifié · aucun nouveau son · fichiers lus directement depuis leur emplacement."
                    }
                    scanningMusicFolder = false
                }
            } catch (e: Exception) {
                runOnUiThread {
                    scanningMusicFolder = false
                    status.text = "Analyse du dossier musical impossible : ${e.message ?: "accès SD à renouveler"}"
                }
            }
        }
    }

    private fun chooseAudio(forPlaylist: String? = null) {
        pendingAudioPlaylistName = forPlaylist.orEmpty()
        if (forPlaylist != null) activatePlaylist(forPlaylist)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/mp4", "application/mp4"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQUEST_AUDIO)
    }

    @Deprecated("Use Activity Result API in a later UI refinement")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQUEST_EXPORT_JSON) { data.data?.let { writeLibraryJson(it) }; return }
        if (requestCode == REQUEST_IMPORT_JSON) { data.data?.let { readLibraryJson(it) }; return }
        if (requestCode == REQUEST_EXPORT_AUDIO_FOLDER) { data.data?.let { exportAudioToFolder(it) }; return }
        if (requestCode == REQUEST_PLAYLIST_FOLDER) { data.data?.let { uri ->
            val grantFlags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try { contentResolver.takePersistableUriPermission(uri, grantFlags or Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            val target = pendingPlaylistFolderName.ifBlank { activePlaylistName }
            playlistFolderUris[target] = uri.toString()
            saveLibrary()
            status.text = "Dossier associé à la playlist « " + target + " ». Analyse des morceaux…"
            scanPlaylistFolder(target, uri)
        }; return }
        if (requestCode == REQUEST_MUSIC_FOLDER) { data.data?.let { uri ->
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            musicFolderUri = uri
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_MUSIC_FOLDER, uri.toString()).apply()
            status.text = "Dossier musical mémorisé · les nouveaux sons seront détectés sans copie."
            scanWatchedMusicFolder(forceMessage = true)
        }; return }
        if (requestCode == REQUEST_DOWNLOAD_FOLDER) { data.data?.let { uri ->
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
            downloadFolderUri = uri
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_DOWNLOAD_FOLDER, uri.toString()).apply()
            savePendingDownload()
        }; return }
        if (requestCode != REQUEST_AUDIO) return
        val selected = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) selected.add(clip.getItemAt(i).uri)
        } ?: data.data?.let { selected.add(it) }
        val targetPlaylist = pendingAudioPlaylistName.takeIf { it.isNotBlank() && playlists.containsKey(it) }
        pendingAudioPlaylistName = ""
        var added = 0
        selected.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            if (!tracks.contains(uri)) {
                tracks.add(uri)
                names.add(queryDisplayName(uri))
                added++
            }
            if (targetPlaylist != null) playlists.getOrPut(targetPlaylist) { linkedSetOf() }.add(uri.toString())
        }
        saveLibrary()
        if (targetPlaylist != null) {
            activePlaylistName = targetPlaylist
            filter = FILTER_PLAYLIST
            selectedPlaylistButton?.text = "♫ $targetPlaylist  ▾"
            refreshUniversPage()
            status.text = "$added nouveau(x) fichier(s) ajouté(s) à la bibliothèque et à la playlist « $targetPlaylist »."
        } else {
            filter = FILTER_ALL
            status.text = "$added nouveau(x) titre(s) ajouté(s) · ${tracks.size} au total"
        }
        refreshTracks()
    }

    private fun queryDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: (uri.lastPathSegment?.substringAfterLast('/') ?: "Fichier audio")
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast('/') ?: "Fichier audio"
        }
    }

    private fun setFilter(value: String) {
        filter = value
        refreshTracks()
    }

    private fun refreshTracks() {
        if (!::tracksBox.isInitialized) return
        tracksBox.removeAllViews()
        val visible = tracks.indices.filter { index ->
            val matchesFilter = when {
                filter == FILTER_FAVORITES -> favorites.contains(tracks[index].toString())
                filter == FILTER_RECENT -> lastPlayedAt.containsKey(tracks[index].toString())
                filter == FILTER_RECOMMENDED -> favorites.contains(tracks[index].toString()) || (playCounts[tracks[index].toString()] ?: 0) > 0
                filter == FILTER_PLAYLIST -> playlists[activePlaylistName]?.contains(tracks[index].toString()) == true
                filter.startsWith(CATEGORY_PREFIX) -> categories[filter.removePrefix(CATEGORY_PREFIX)]?.contains(tracks[index].toString()) == true
                else -> true
            }
            val key = tracks[index].toString()
            val tags = audioTags[key]
            val metadataMatch = tags?.optString("artist").orEmpty().lowercase().contains(searchQuery) ||
                tags?.optString("album").orEmpty().lowercase().contains(searchQuery)
            matchesFilter && (searchQuery.isBlank() || names[index].lowercase().contains(searchQuery) || metadataMatch)
        }
        val sortMode = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("track_sort", 2)
        val orderedVisible = when (filter) {
            FILTER_RECENT -> visible.sortedByDescending { lastPlayedAt[tracks[it].toString()] ?: 0L }
            FILTER_RECOMMENDED -> visible.sortedWith(compareByDescending<Int> { playCounts[tracks[it].toString()] ?: 0 }.thenByDescending { favorites.contains(tracks[it].toString()) })
            else -> when (sortMode) { 0 -> visible.sortedBy { names[it].lowercase() }; 1 -> visible.sortedByDescending { names[it].lowercase() }; else -> visible }
        }
        if (orderedVisible.isEmpty()) {
            tracksBox.addView(TextView(this).apply {
                text = when {
                    filter == FILTER_FAVORITES -> "Aucun favori. Utilise le cœur à côté d'un titre."
                    filter == FILTER_RECENT -> "Les titres écoutés apparaîtront ici automatiquement."
                    filter == FILTER_RECOMMENDED -> "Ajoute des favoris ou écoute quelques titres pour créer tes recommandations locales."
                    filter == FILTER_PLAYLIST -> "Playlist « " + activePlaylistName + " » vide. Ajoute des titres avec le bouton +."
                    filter.startsWith(CATEGORY_PREFIX) -> "Cet univers ne contient aucun morceau."
                    else -> "Aucun titre. Utilise « Ajouter des musiques »."
                }
                setTextColor(LeafColour.WALNUT)
                setPadding(0, 12, 0, 12)
            })
            return
        }
        orderedVisible.forEach { index ->
            val uriKey = tracks[index].toString()
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 2, 0, 2)
            }
            val title = TextView(this).apply {
                val tags = audioTags[uriKey]
                val artist = tags?.optString("artist")?.takeIf { !it.isNullOrBlank() }
                val album = tags?.optString("album")?.takeIf { !it.isNullOrBlank() }
                val details = listOfNotNull(artist, album).joinToString(" · ").ifBlank { storageLabel(tracks[index]) }
                text = (if (index == currentIndex) "♫  " else "♪  ") + names[index] + "\n" + details
                textSize = 13f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (index == currentIndex) LeafColour.PRIMARY else LeafColour.TEXT)
                setPadding(8, 8, 4, 8)
                setOnClickListener { play(index) }
            }
            line.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(actionButton("⋮") { showTrackActions(index) })
            line.setBackgroundColor(LeafColour.SURFACE)
            tracksBox.addView(line)
            tracksBox.addView(View(this).apply { setBackgroundColor(LeafColour.BORDER) },
                LinearLayout.LayoutParams(-1, 1))
        }
    }

    private fun showTrackActions(index: Int) {
        if (index !in tracks.indices) return
        val uriKey = tracks[index].toString()
        val isFavorite = favorites.contains(uriKey)
        val isInCurrent = if (filter.startsWith(CATEGORY_PREFIX)) {
            categories[filter.removePrefix(CATEGORY_PREFIX)]?.contains(uriKey) == true
        } else playlists[activePlaylistName]?.contains(uriKey) == true
        val actions = arrayOf(
            if (isFavorite) "Retirer des favoris" else "Ajouter aux favoris",
            if (isInCurrent) "Retirer de la sélection actuelle" else "Ajouter à la sélection actuelle",
            "Partager le morceau",
            "Retirer de la bibliothèque"
        )
        AlertDialog.Builder(this).setTitle(names[index]).setItems(actions) { _, choice ->
            when (choice) {
                0 -> {
                    if (!favorites.add(uriKey)) favorites.remove(uriKey)
                    saveLibrary(); refreshTracks()
                }
                1 -> {
                    if (filter.startsWith(CATEGORY_PREFIX)) {
                        val category = filter.removePrefix(CATEGORY_PREFIX)
                        val selected = categories.getOrPut(category) { linkedSetOf() }
                        if (!selected.add(uriKey)) selected.remove(uriKey)
                    } else {
                        val selected = playlists.getOrPut(activePlaylistName) { linkedSetOf() }
                        if (!selected.add(uriKey)) selected.remove(uriKey)
                    }
                    if (!filter.startsWith(CATEGORY_PREFIX) && filter != FILTER_ALL) filter = FILTER_PLAYLIST
                    saveLibrary(); refreshTracks(); refreshUniversPage()
                    status.text = if (filter == FILTER_ALL) {
                        val action = if (isInCurrent) "retiré de" else "ajouté à"
                        "Morceau $action « $activePlaylistName » · tu peux continuer à parcourir la bibliothèque."
                    } else "Playlist « $activePlaylistName » mise à jour."
                }
                2 -> shareAudio(tracks[index], names[index])
                3 -> AlertDialog.Builder(this)
                    .setMessage("Retirer ce morceau de la bibliothèque ? Le fichier original ne sera pas supprimé.")
                    .setNegativeButton("Annuler", null)
                    .setPositiveButton("Retirer") { _, _ -> removeTrack(index) }
                    .show()
            }
        }.show()
    }

    private fun shareAudio(uri: Uri, title: String) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(share, "Partager « $title »")) }
            .onFailure { status.text = "Partage impossible pour ce fichier : ${it.message ?: "erreur"}" }
    }

    private fun removeTrack(index: Int) {
        if (index !in tracks.indices) return
        val removed = tracks.removeAt(index)
        names.removeAt(index)
        favorites.remove(removed.toString())
        playlists.values.forEach { it.remove(removed.toString()) }
        categories.values.forEach { it.remove(removed.toString()) }
        if (currentIndex == index) {
            controller?.stop()
            controller?.clearMediaItems()
            currentIndex = -1
        } else if (currentIndex > index) currentIndex--
        saveLibrary()
        refreshTracks()
        status.text = "Titre retiré de la bibliothèque (le fichier original est conservé)."
    }

    private fun play(index: Int) {
        if (index !in tracks.indices) return
        val mediaController = controller ?: run {
            status.text = "Le lecteur se connecte encore…"
            return
        }
        val playlistIndexes = tracks.indices.filter { i ->
            val key = tracks[i].toString()
            when (filter) {
                FILTER_PLAYLIST -> playlists[activePlaylistName]?.contains(key) == true
                FILTER_FAVORITES -> favorites.contains(key)
                FILTER_RECENT -> lastPlayedAt.containsKey(key)
                FILTER_RECOMMENDED -> favorites.contains(key) || (playCounts[key] ?: 0) > 0
                else -> if (filter.startsWith(CATEGORY_PREFIX)) categories[filter.removePrefix(CATEGORY_PREFIX)]?.contains(key) == true else true
            }
        }
        val queueIndexes = if (index in playlistIndexes) playlistIndexes else tracks.indices.toList()
        val queuePosition = queueIndexes.indexOf(index).coerceAtLeast(0)
        currentIndex = index
        val playedKey = tracks[index].toString()
        playCounts[playedKey] = (playCounts[playedKey] ?: 0) + 1
        lastPlayedAt[playedKey] = System.currentTimeMillis()
        val selectedTags = readAudioTags(tracks[index])
        val playlistQueue = filter == FILTER_PLAYLIST
        if (playlistQueue) playingPlaylistName = activePlaylistName
        val queueArtist = if (playlistQueue) "LeafSound · Playlist · " + activePlaylistName else ""
        val items = queueIndexes.map { i ->
            val tags = audioTags[tracks[i].toString()] ?: JSONObject()
            MediaItem.Builder()
                .setUri(tracks[i])
                .setMediaMetadata(MediaMetadata.Builder().setTitle(names[i])
                    .setArtist(if (playlistQueue) queueArtist else tags.optString("artist").ifBlank { if (i == index) selectedTags.optString("artist", "Artiste inconnu") else "Artiste inconnu" })
                    .setAlbumTitle(tags.optString("album").ifBlank { "Album inconnu" }).build())
                .build()
        }
        saveLibrary()
        mediaController.setMediaItems(items, queuePosition, 0L)
        mediaController.prepare()
        mediaController.play()
        status.text = "Lecture : " + names[index]
        refreshTracks()
    }

    private fun togglePlayback() {
        val p = controller ?: return
        when {
            tracks.isEmpty() -> status.text = "Ajoute d'abord un fichier audio."
            p.isPlaying -> p.pause()
            p.mediaItemCount > 0 -> p.play()
            else -> play(if (currentIndex >= 0) currentIndex else 0)
        }
    }

    private fun next() {
        val p = controller
        if (p != null && p.mediaItemCount > 0) p.seekToNextMediaItem()
        else if (tracks.isNotEmpty()) play((currentIndex + 1).mod(tracks.size))
    }

    private fun previous() {
        val p = controller
        if (p != null && p.mediaItemCount > 0) p.seekToPreviousMediaItem()
        else if (tracks.isNotEmpty()) play(if (currentIndex <= 0) tracks.lastIndex else currentIndex - 1)
    }

    private fun showArtistAlbumBrowser() {
        val artists = audioTags.values.map { it.optString("artist").trim() }.filter { it.isNotBlank() }.distinct().sorted()
        val albums = audioTags.values.map { it.optString("album").trim() }.filter { it.isNotBlank() }.distinct().sorted()
        if (artists.isEmpty() && albums.isEmpty()) {
            status.text = "Lance d'abord « Indexer artistes, albums et doublons » pour analyser les tags disponibles."
            return
        }
        AlertDialog.Builder(this).setTitle("Explorer la bibliothèque")
            .setItems(arrayOf("Artistes (${artists.size})", "Albums (${albums.size})")) { _, choice ->
                val values = if (choice == 0) artists else albums
                val label = if (choice == 0) "Artistes" else "Albums"
                AlertDialog.Builder(this).setTitle(label)
                    .setItems(values.toTypedArray()) { _, selected ->
                        searchField.setText(values[selected])
                        status.text = "Bibliothèque filtrée par $label : ${values[selected]}"
                    }.setNegativeButton("Fermer", null).show()
            }.setNegativeButton("Annuler", null).show()
    }
    private fun indexLibraryMetadata() {
        if (indexingMetadata) { status.text = "Indexation artiste/album déjà en cours…"; return }
        if (tracks.isEmpty()) { status.text = "Ajoute d'abord des musiques ou choisis ton dossier SD."; return }
        indexingMetadata = true
        val snapshot = tracks.toList()
        val alreadyIndexed = audioTags.keys.toSet()
        status.text = "Indexation de ${snapshot.size} fichiers audio en arrière-plan…"
        downloadExecutor.execute {
            val indexed = linkedMapOf<String, JSONObject>()
            snapshot.forEach { uri ->
                val key = uri.toString()
                if (key in alreadyIndexed) return@forEach
                val tags = JSONObject()
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    tags.put("artist", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty())
                    tags.put("album", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty())
                    tags.put("title", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty())
                    tags.put("durationMs", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
                    if (tags.optString("artist").isNotBlank() || tags.optString("album").isNotBlank() || tags.optString("title").isNotBlank()) indexed[key] = tags
                } catch (_: Exception) {
                    // Some formats/providers do not expose embedded metadata.
                } finally { runCatching { retriever.release() } }
            }
            runOnUiThread {
                audioTags.putAll(indexed)
                val signatures = snapshot.mapNotNull { uri ->
                    val tags = audioTags[uri.toString()] ?: return@mapNotNull null
                    val title = tags.optString("title").trim().lowercase()
                    val artist = tags.optString("artist").trim().lowercase()
                    val duration = tags.optLong("durationMs", 0L)
                    if (title.isBlank() || artist.isBlank() || duration <= 0L) null else "$title|$artist|$duration"
                }
                val duplicateCount = signatures.size - signatures.toSet().size
                indexingMetadata = false
                saveLibrary()
                refreshTracks()
                status.text = "Indexation terminée : ${audioTags.size} fiches artiste/album disponibles · $duplicateCount doublon(s) probable(s). Aucun fichier supprimé."
            }
        }
    }
    private fun readAudioTags(uri: Uri): JSONObject {
        val key = uri.toString()
        audioTags[key]?.let { return it }
        val tags = JSONObject()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            tags.put("artist", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty())
            tags.put("album", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty())
            tags.put("title", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty())
            tags.put("durationMs", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L)
        } catch (_: Exception) {
            tags.put("artist", "").put("album", "").put("durationMs", 0L)
        } finally { runCatching { retriever.release() } }
        audioTags[key] = tags
        return tags
    }

    private fun loadLibrary() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val savedUris = readStringArray(prefs.getString(KEY_URIS, null))
        val savedNames = readStringArray(prefs.getString(KEY_NAMES, null))
        savedUris.forEachIndexed { index, value ->
            try {
                val uri = Uri.parse(value)
                contentResolver.openFileDescriptor(uri, "r")?.close()
                tracks.add(uri)
                names.add(savedNames.getOrNull(index) ?: queryDisplayName(uri))
            } catch (_: Exception) {
                // Ignore unavailable files or revoked document permissions.
            }
        }
        favorites.addAll(readStringArray(prefs.getString(KEY_FAVORITES, null)))
        runCatching {
            val counts = JSONObject(prefs.getString(KEY_PLAY_COUNTS, "{}") ?: "{}")
            counts.keys().forEach { key -> playCounts[key] = counts.optInt(key, 0) }
        }
        runCatching {
            val recent = JSONObject(prefs.getString(KEY_LAST_PLAYED, "{}") ?: "{}")
            recent.keys().forEach { key -> lastPlayedAt[key] = recent.optLong(key, 0L) }
        }
        val rawFolders = prefs.getString(KEY_PLAYLIST_FOLDERS, null)
        if (!rawFolders.isNullOrBlank()) runCatching {
            val folderJson = JSONObject(rawFolders)
            folderJson.keys().forEach { name -> playlistFolderUris[name] = folderJson.optString(name) }
        }
        val raw = prefs.getString(KEY_PLAYLISTS, null)
        if (!raw.isNullOrBlank()) try {
            val obj = org.json.JSONObject(raw)
            obj.keys().forEach { name -> playlists[name] = readStringArray(obj.optJSONArray(name)?.toString()).toCollection(linkedSetOf()) }
        } catch (_: Exception) {}
        if (playlists.isEmpty()) {
            val legacy = readStringArray(prefs.getString("playlist", null)).toCollection(linkedSetOf())
            playlists["Ma playlist"] = legacy
        }
        activePlaylistName = prefs.getString(KEY_ACTIVE_PLAYLIST, null)?.takeIf { playlists.containsKey(it) } ?: playlists.keys.first()
        val rawTree = prefs.getString(KEY_PLAYLIST_TREE, null)
        if (!rawTree.isNullOrBlank()) try {
            val tree = JSONObject(rawTree)
            tree.keys().forEach { category ->
                val subJson = tree.optJSONObject(category) ?: JSONObject()
                val children = linkedMapOf<String, LinkedHashSet<String>>()
                subJson.keys().forEach { subcategory ->
                    children[subcategory] = readStringArray(subJson.optJSONArray(subcategory)?.toString())
                        .filter { playlists.containsKey(it) }.toCollection(linkedSetOf())
                }
                playlistTree[category] = children
            }
        } catch (_: Exception) {}
        val rawCategories = prefs.getString(KEY_CATEGORIES, null)
        if (!rawCategories.isNullOrBlank()) try {
            val obj = JSONObject(rawCategories)
            val savedOrder = readStringArray(prefs.getString(KEY_CATEGORY_ORDER, null))
            savedOrder.forEach { name -> if (obj.has(name)) categories[name] = readStringArray(obj.optJSONArray(name)?.toString()).toCollection(linkedSetOf()) }
            obj.keys().forEach { name -> if (!categories.containsKey(name)) categories[name] = readStringArray(obj.optJSONArray(name)?.toString()).toCollection(linkedSetOf()) }
        } catch (_: Exception) {}
        val rawCategoryIcons = prefs.getString(KEY_CATEGORY_ICONS, null)
        if (!rawCategoryIcons.isNullOrBlank()) try {
            val obj = JSONObject(rawCategoryIcons)
            obj.keys().forEach { name -> categoryIcons[name] = obj.optString(name, "🎵") }
        } catch (_: Exception) {}
        categories.keys.forEach { categoryIcons.putIfAbsent(it, "🎵") }
        activeCategoryName = prefs.getString(KEY_ACTIVE_CATEGORY, null).orEmpty().takeIf { categories.containsKey(it) } ?: categories.keys.firstOrNull().orEmpty()
        downloadFolderUri = prefs.getString(KEY_DOWNLOAD_FOLDER, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val valid = tracks.map { it.toString() }.toSet()
        favorites.retainAll(valid)
        playCounts.keys.retainAll(valid)
        lastPlayedAt.keys.retainAll(valid)
        playlists.values.forEach { it.retainAll(valid) }
        categories.values.forEach { it.retainAll(valid) }
    }

    private fun readStringArray(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveLibrary() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        fun encode(values: Collection<String>) = JSONArray(values).toString()
        val savedLists = org.json.JSONObject()
        playlists.forEach { (name, values) -> savedLists.put(name, JSONArray(values)) }
        val savedFolders = JSONObject()
        playlistFolderUris.forEach { (name, uri) -> if (playlists.containsKey(name)) savedFolders.put(name, uri) }
        val savedCategories = JSONObject()
        categories.forEach { (name, values) -> savedCategories.put(name, JSONArray(values)) }
        val savedTree = JSONObject()
        playlistTree.forEach { (category, subcategories) ->
            val subJson = JSONObject()
            subcategories.forEach { (subcategory, assigned) -> subJson.put(subcategory, JSONArray(assigned)) }
            savedTree.put(category, subJson)
        }
        val savedCategoryIcons = JSONObject()
        categoryIcons.forEach { (name, emoji) -> savedCategoryIcons.put(name, emoji) }
        val countsJson = JSONObject().apply { playCounts.forEach { (key, value) -> put(key, value) } }
        val recentJson = JSONObject().apply { lastPlayedAt.forEach { (key, value) -> put(key, value) } }
        prefs.edit().putString(KEY_URIS, encode(tracks.map { it.toString() }))
            .putString(KEY_NAMES, encode(names)).putString(KEY_FAVORITES, encode(favorites))
            .putString(KEY_PLAYLISTS, savedLists.toString()).putString(KEY_PLAYLIST_FOLDERS, savedFolders.toString()).putString(KEY_ACTIVE_PLAYLIST, activePlaylistName)
            .putString(KEY_CATEGORIES, savedCategories.toString()).putString(KEY_CATEGORY_ICONS, savedCategoryIcons.toString())
            .putString(KEY_PLAYLIST_TREE, savedTree.toString()).putBoolean(KEY_TREE_INITIALIZED, true)
            .putString(KEY_CATEGORY_ORDER, JSONArray(categories.keys).toString())
            .putString(KEY_ACTIVE_CATEGORY, activeCategoryName)
            .putString(KEY_PLAY_COUNTS, countsJson.toString()).putString(KEY_LAST_PLAYED, recentJson.toString()).apply()
        // Private rolling snapshot: serialize the current state, then write atomically off the UI thread.
        val snapshot = runCatching { buildBackupJson().toString(2) }.getOrNull()
        if (snapshot != null) runCatching {
            downloadExecutor.execute {
                val atomic = AtomicFile(File(filesDir, "LeafSound-autosave.json"))
                var stream: FileOutputStream? = null
                try {
                    val output = atomic.startWrite()
                    stream = output
                    output.write(snapshot.toByteArray(Charsets.UTF_8))
                    atomic.finishWrite(output)
                } catch (_: Exception) {
                    stream?.let { atomic.failWrite(it) }
                }
            }
        }
    }

    override fun onDestroy() {
        sleepTimerRunnable?.let { sleepTimerHandler.removeCallbacks(it) }
        sleepTimerRunnable = null
        playerListener?.let { controller?.removeListener(it) }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        browserDialog?.dismiss()
        downloadExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_AUDIO = 4101
        private const val REQUEST_NOTIFICATIONS = 4102
        private const val REQUEST_EXPORT_JSON = 4103
        private const val REQUEST_IMPORT_JSON = 4104
        private const val REQUEST_EXPORT_AUDIO_FOLDER = 4105
        private const val REQUEST_DOWNLOAD_FOLDER = 4106
        private const val REQUEST_MUSIC_FOLDER = 4107
        private const val REQUEST_PLAYLIST_FOLDER = 4108
        private const val PREFS = "leafsound_library"
        private const val KEY_URIS = "uris"
        private const val KEY_NAMES = "names"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_PLAY_COUNTS = "play_counts"
        private const val KEY_LAST_PLAYED = "last_played_at"
        private const val KEY_PLAYLISTS = "playlists"
        private const val KEY_PLAYLIST_FOLDERS = "playlist_folder_uris"
        private const val KEY_ACTIVE_PLAYLIST = "active_playlist"
        private const val KEY_CATEGORIES = "music_categories"
        private const val KEY_PLAYLIST_TREE = "music_playlist_tree"
        private const val KEY_TREE_INITIALIZED = "music_playlist_tree_initialized"
        private const val KEY_CATEGORY_ICONS = "music_category_icons"
        private const val KEY_CATEGORY_ORDER = "music_category_order"
        private const val KEY_ACTIVE_CATEGORY = "active_category"
        private const val KEY_DOWNLOAD_FOLDER = "download_folder_uri"
        private const val KEY_MUSIC_FOLDER = "music_folder_uri"
        private const val KEY_THEME = "leaf_theme"
        private const val KEY_LAST_WEB = "last_web_url"
        private const val KEY_BOOKMARKS = "browser_bookmarks"
        private const val FILTER_ALL = "all"
        private const val FILTER_FAVORITES = "favorites"
        private const val FILTER_RECENT = "recent"
        private const val FILTER_RECOMMENDED = "recommended"
        private const val FILTER_PLAYLIST = "playlist"
        private const val CATEGORY_PREFIX = "category:"
    }
}
