package com.example.ui.settings

import android.content.res.AssetManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R

private data class OpenSourceLicenceEntry(
    val library: String,
    val licence: String,
    val note: String,
)

private val Stage1Licences = listOf(
    OpenSourceLicenceEntry("libsignal 0.110.0 · Signal Messenger", "AGPLv3", "One-to-one encryption and safety numbers. See assets/libsignal-AGPL-3.0.txt and assets/acknowledgments/libsignal.md."),
    OpenSourceLicenceEntry("desugar_jdk_libs", "GPLv2 with Classpath Exception", "Java API compatibility on older Android versions."),
    OpenSourceLicenceEntry("AndroidX WorkManager 2.10.1", "Apache Licence 2.0", "Deferred one-time message synchronisation."),
    OpenSourceLicenceEntry("CameraX and ZXing Core", "Apache Licence 2.0 · BSD terms for libyuv", "In-memory offline QR scanning and display."),
    OpenSourceLicenceEntry(
        library = "SQLCipher for Android Community Edition (net.zetetic:sqlcipher-android)",
        licence = "BSD 3-Clause Licence",
        note = "Maintained open-source AES-256 SQLite database encryption engine with 16 KB page-size support.",
    ),
    OpenSourceLicenceEntry(
        library = "Kotlin Standard Library & Kotlinx Coroutines",
        licence = "Apache Licence 2.0",
        note = "Structured concurrency and asynchronous Flow pipelines.",
    ),
    OpenSourceLicenceEntry(
        library = "AndroidX Jetpack Compose & Material 3",
        licence = "Apache Licence 2.0",
        note = "Native declarative Android user interface and Material 3 components.",
    ),
    OpenSourceLicenceEntry(
        library = "AndroidX Room & SQLite",
        licence = "Apache Licence 2.0",
        note = "Compile-time verified SQLite data access layer.",
    ),
    OpenSourceLicenceEntry(
        library = "AndroidX DataStore Preferences",
        licence = "Apache Licence 2.0",
        note = "Lightweight asynchronous non-sensitive preference storage.",
    ),
    OpenSourceLicenceEntry(
        library = "AndroidX Navigation Compose & Lifecycle",
        licence = "Apache Licence 2.0",
        note = "Native Android navigation backstack and lifecycle-aware state collection.",
    ),
)

@Composable
internal fun LicenceAction(onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().testTag("licences_action")) {
        Text(stringResource(R.string.licences_action))
    }
}

@Composable
internal fun SourceOffer() {
    Column(Modifier.fillMaxWidth().testTag("source_offer"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.licences_source, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        val page = BuildConfig.SOURCE_INDEX
        if (page.isEmpty()) {
            Text(stringResource(R.string.licences_offline))
        } else {
            SourceDownload(page)
        }
    }
}

@Composable
internal fun SourceDownload(page: String) {
    val browser = LocalUriHandler.current
    var failed by remember(page) { mutableStateOf(false) }
    Text(stringResource(R.string.licences_download))
    Text(page)
    OutlinedButton(
        onClick = {
            failed = try {
                browser.openUri(page)
                false
            } catch (_: IllegalArgumentException) {
                true
            } catch (_: SecurityException) {
                true
            }
        },
        modifier = Modifier.testTag("source_download"),
    ) {
        Text(stringResource(R.string.licences_open))
    }
    if (failed) Text(stringResource(R.string.licences_no_browser))
}

// Preserve the packaged text, using paragraph breaks to keep long sections scrollable.
internal fun licenceParagraphs(assets: AssetManager): List<String> =
    assets.open("libsignal-AGPL-3.0.txt").bufferedReader().use { it.readText() }.split("\n\n")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicencesScreen(
    onNavigateBack: () -> Unit,
) {
    var fullLicence by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    BackHandler(enabled = fullLicence) { fullLicence = false }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = { if (fullLicence) fullLicence = false else onNavigateBack() },
                            modifier = Modifier.testTag("licences_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_navigate_back),
                            )
                        }
                    },
                    title = {
                        Text(
                            text = stringResource(if (fullLicence) R.string.licences_full_title else R.string.licences_title),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                        navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val content = Modifier.widthIn(max = 680.dp).fillMaxSize()
            if (fullLicence) {
                val assets = LocalContext.current.assets
                val paragraphs = remember(assets) { licenceParagraphs(assets) }
                LazyColumn(
                    modifier = content.testTag("licences_full_text"),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(paragraphs) { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                return@Box
            }
            LazyColumn(
                modifier = content.testTag("licences_list"),
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        stringResource(R.string.licences_app, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                item { Text(stringResource(R.string.licences_copyright)) }
                item { Text(stringResource(R.string.licences_grant)) }
                item { Text(stringResource(R.string.licences_warranty)) }
                item {
                    OutlinedButton(onClick = { fullLicence = true }, modifier = Modifier.testTag("licences_view")) {
                        Text(stringResource(R.string.licences_view))
                    }
                }
                item { SourceOffer() }
                item { Text(stringResource(R.string.licences_package)) }
                items(Stage1Licences) { entry ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = entry.library,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = entry.licence,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = entry.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
