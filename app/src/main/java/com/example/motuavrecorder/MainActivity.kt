package com.example.motuavrecorder

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var songTakeText: TextView
    private lateinit var statusText: TextView
    private lateinit var vocalMeter: ProgressBar
    private lateinit var bassMeter: ProgressBar
    private lateinit var recordButton: Button
    private lateinit var switchCameraButton: Button
    private lateinit var changeSongButton: Button
    private lateinit var openFolderButton: Button

    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var useFrontCamera = true
    private var isRecording = false
    private var currentSongName = "Untitled"
    private var currentTakeName = "Take_01"
    private var currentTempDir: File? = null

    private val stemRecorder by lazy {
        DualStemRecorder(this) { vocalLvl, bassLvl, modeLabel ->
            runOnUiThread {
                vocalMeter.progress = vocalLvl
                bassMeter.progress = bassLvl
                if (isRecording) {
                    statusText.text = "$modeLabel • $currentSongName/$currentTakeName"
                }
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.all { it }) {
            startCamera()
            promptForSongName()
        } else {
            statusText.text = "Camera & Audio permissions required"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        songTakeText = findViewById(R.id.songTakeText)
        statusText = findViewById(R.id.statusText)
        vocalMeter = findViewById(R.id.vocalMeter)
        bassMeter = findViewById(R.id.bassMeter)
        recordButton = findViewById(R.id.recordButton)
        switchCameraButton = findViewById(R.id.switchCameraButton)
        changeSongButton = findViewById(R.id.changeSongButton)
        openFolderButton = findViewById(R.id.openFolderButton)

        switchCameraButton.setOnClickListener {
            useFrontCamera = !useFrontCamera
            startCamera()
            statusText.text = if (useFrontCamera) "Switched to Selfie Camera" else "Switched to Back Camera"
        }

        changeSongButton.setOnClickListener {
            if (!isRecording) promptForSongName()
        }

        openFolderButton.setOnClickListener {
            openDocumentsFolder()
        }

        recordButton.setOnClickListener {
            if (isRecording) stopSession() else startSession()
        }

        if (hasPermissions()) {
            startCamera()
            promptForSongName()
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    private fun openDocumentsFolder() {
        val candidates = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments%2FMOTU_AV_Recorder")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            Intent("android.provider.action.BROWSE").apply {
                data = Uri.parse("content://com.android.externalstorage.documents/root/primary")
            },
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        statusText.text = "Open Files -> Documents/MOTU_AV_Recorder/$currentSongName/$currentTakeName"
    }

    private fun hasPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun promptForSongName() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            hint = "Enter song name (e.g. Midnight Groove)"
            setText(if (currentSongName == "Untitled") "" else currentSongName)
        }

        AlertDialog.Builder(this)
            .setTitle("Song Name")
            .setMessage("Each take saves video + vocal/bass WAV + mix MP3 in Documents/MOTU_AV_Recorder/<Song>/Take_XX/")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Set Song") { _, _ ->
                val raw = input.text.toString().trim()
                currentSongName = sanitizeFolderName(raw.ifEmpty { "Untitled" })
                updateTakeLabel()
            }
            .show()
    }

    private fun sanitizeFolderName(name: String): String {
        val forbidden = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
        val cleaned = buildString {
            for (ch in name) {
                append(if (ch in forbidden || ch.isWhitespace()) '_' else ch)
            }
        }
        return cleaned.trim('_').ifEmpty { "Untitled" }
    }

    private fun getSongTempDir(songName: String): File {
        return File(cacheDir, "sessions/$songName").apply { mkdirs() }
    }

    private fun nextTakeName(songName: String): String {
        val prefs = getSharedPreferences("motu_takes", MODE_PRIVATE)
        val last = prefs.getInt("last_$songName", 0)
        return String.format(Locale.US, "Take_%02d", last + 1)
    }

    private fun bumpTakeCounter(songName: String) {
        val prefs = getSharedPreferences("motu_takes", MODE_PRIVATE)
        val last = prefs.getInt("last_$songName", 0)
        prefs.edit().putInt("last_$songName", last + 1).apply()
    }

    private fun updateTakeLabel() {
        currentTakeName = nextTakeName(currentSongName)
        songTakeText.text = "Song: $currentSongName | $currentTakeName"
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)

            val selector = if (useFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(this, selector, preview, videoCapture)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startSession() {
        currentTakeName = nextTakeName(currentSongName)
        val tempDir = File(getSongTempDir(currentSongName), currentTakeName).apply { mkdirs() }
        currentTempDir = tempDir

        val videoFile = File(tempDir, "video.mp4")
        val vocalFile = File(tempDir, "vocal.wav")
        val bassFile = File(tempDir, "bass.wav")
        val mixRefFile = File(tempDir, "reference_mix.wav")

        stemRecorder.start(vocalFile, bassFile, mixRefFile)

        val vc = videoCapture ?: return
        val outputOptions = FileOutputOptions.Builder(videoFile).build()
        activeRecording = vc.output
            .prepareRecording(this, outputOptions)
            .start(ContextCompat.getMainExecutor(this)) { }

        isRecording = true
        switchCameraButton.isEnabled = false
        changeSongButton.isEnabled = false
        recordButton.text = "Stop Recording"
        songTakeText.text = "Song: $currentSongName | $currentTakeName"
        statusText.text = "Recording -> $currentSongName/$currentTakeName"
    }

    private fun stopSession() {
        activeRecording?.stop()
        activeRecording = null
        stemRecorder.stop()
        isRecording = false
        switchCameraButton.isEnabled = true
        changeSongButton.isEnabled = true
        recordButton.text = "Start Recording"

        val tempDir = currentTempDir
        val relTakePath = "$currentSongName/$currentTakeName"
        if (tempDir != null) {
            Thread {
                val rawVideo = File(tempDir, "video.mp4")
                val vocalWav = File(tempDir, "vocal.wav")
                val bassWav = File(tempDir, "bass.wav")
                val mixWav = File(tempDir, "reference_mix.wav")
                val mixMp3 = File(tempDir, "reference_mix.mp3")
                val mixM4a = File(tempDir, "reference_mix.m4a")
                val muxedVideo = File(tempDir, "video_with_mix.mp4")

                val encodedAudio = MediaExporter.encodeWavToCompressedAudio(mixWav, mixMp3, mixM4a)
                val finalVideo = if (MediaExporter.muxVideoWithAudio(rawVideo, encodedAudio, muxedVideo)) {
                    muxedVideo
                } else {
                    rawVideo
                }

                val outputs = listOfNotNull(
                    finalVideo.takeIf { it.exists() && it.length() > 0 }?.let { Triple(it, "video/mp4", "video.mp4") },
                    vocalWav.takeIf { it.exists() && it.length() > 0 }?.let { Triple(it, "audio/wav", "vocal.wav") },
                    bassWav.takeIf { it.exists() && it.length() > 0 }?.let { Triple(it, "audio/wav", "bass.wav") },
                    mixWav.takeIf { it.exists() && it.length() > 0 }?.let { Triple(it, "audio/wav", "reference_mix.wav") },
                    encodedAudio.takeIf { it.exists() && it.length() > 0 && it != mixWav }?.let {
                        val mime = if (it.extension == "mp3") "audio/mpeg" else "audio/mp4"
                        Triple(it, mime, it.name)
                    }
                )

                for ((f, mime, displayName) in outputs) {
                    publishToDocuments(f, relTakePath, mime, displayName)
                }

                bumpTakeCounter(currentSongName)
                runOnUiThread {
                    statusText.text = "Saved to Documents/MOTU_AV_Recorder/$relTakePath"
                    updateTakeLabel()
                }
            }.start()
        }
    }

    private fun publishToDocuments(
        sourceFile: File,
        relativeTakePath: String,
        mimeType: String,
        displayName: String = sourceFile.name
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOCUMENTS}/MOTU_AV_Recorder/$relativeTakePath/"
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Files.getContentUri("external"), values) ?: return

        resolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { input -> input.copyTo(out) }
        }

        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
}
