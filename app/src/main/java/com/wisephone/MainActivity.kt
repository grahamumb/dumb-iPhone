package com.wisephone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wisephone.apps.AppsScreen
import com.wisephone.apps.AppsViewModel
import com.wisephone.search.BrowserScreen
import com.wisephone.search.PdfScreen
import com.wisephone.search.ScanScreen
import com.wisephone.search.SearchScreen
import com.wisephone.search.SearchViewModel
import com.wisephone.settings.SettingsScreen
import com.wisephone.settings.SettingsViewModel
import com.wisephone.ui.WisephoneTheme

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    SEARCH("search", "Search", Icons.Default.Search),
    APPS("apps", "Apps", Icons.Default.Apps),
    SETTINGS("settings", "Settings", Icons.Default.Settings),
}

/** Routes that take the whole screen (no bottom tab bar). */
private val FULL_SCREEN_ROUTES = listOf("browser", "scan", "pdf")

/** The browsing purpose for pages opened from a QR code; the filter judges them with this in mind. */
private const val QR_PURPOSE =
    "Scanned a QR code out in the world (e.g. a restaurant menu, parking meter, or sign) and opened its link"

class MainActivity : ComponentActivity() {
    /** A link another app asked us to open (ACTION_VIEW). Consumed by the NavHost below. */
    private var incomingUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) incomingUrl = intent.viewUrl()
        val c = (application as WisephoneApp).container

        setContent {
            WisephoneTheme {
                val nav = rememberNavController()
                val backStack by nav.currentBackStackEntryAsState()
                val currentRoute = backStack?.destination?.route

                LaunchedEffect(incomingUrl) {
                    incomingUrl?.let { nav.navigate("browser?url=${Uri.encode(it)}"); incomingUrl = null }
                }

                // One factory per ViewModel type, pulling dependencies from the container.
                val searchVm: SearchViewModel = viewModel(factory = viewModelFactory {
                    initializer { SearchViewModel(c.search) }
                })
                val appsVm: AppsViewModel = viewModel(factory = viewModelFactory {
                    initializer { AppsViewModel(c.apps) }
                })
                val settingsVm: SettingsViewModel = viewModel(factory = viewModelFactory {
                    initializer { SettingsViewModel(c.settings, c.secrets, c.policyChanges, c.claude, c.db) }
                })

                Scaffold(
                    bottomBar = {
                        if (FULL_SCREEN_ROUTES.none { currentRoute?.startsWith(it) == true }) {
                            NavigationBar {
                                Tab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentRoute == tab.route,
                                        onClick = {
                                            nav.navigate(tab.route) {
                                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        icon = { Icon(tab.icon, contentDescription = null) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                        }
                    },
                ) { padding ->
                    NavHost(nav, startDestination = Tab.SEARCH.route, modifier = Modifier.padding(padding)) {
                        composable(Tab.SEARCH.route) {
                            SearchScreen(
                                searchVm,
                                onOpenUrl = { url, purpose ->
                                    nav.navigate("browser?url=${Uri.encode(url)}&purpose=${Uri.encode(purpose)}")
                                },
                                onScan = { nav.navigate("scan") },
                            )
                        }
                        composable(Tab.APPS.route) { AppsScreen(appsVm) }
                        composable(Tab.SETTINGS.route) { SettingsScreen(settingsVm) }
                        composable(
                            "browser?url={url}&purpose={purpose}",
                            arguments = listOf(
                                navArgument("url") { type = NavType.StringType; defaultValue = "" },
                                navArgument("purpose") { type = NavType.StringType; nullable = true; defaultValue = null },
                            ),
                        ) { entry ->
                            val url = entry.arguments?.getString("url").orEmpty()
                            val purpose = entry.arguments?.getString("purpose")
                            BrowserScreen(
                                startUrl = url,
                                purpose = purpose,
                                filter = c.urlFilter,
                                onOpenPdf = { pdf ->
                                    nav.navigate("pdf?url=${Uri.encode(pdf)}&purpose=${Uri.encode(purpose.orEmpty())}")
                                },
                                onExit = { nav.popBackStack() },
                            )
                        }
                        composable("scan") {
                            ScanScreen(
                                onUrl = { url ->
                                    // Replace the scanner with the browser, so Back returns to Search.
                                    nav.navigate("browser?url=${Uri.encode(url)}&purpose=${Uri.encode(QR_PURPOSE)}") {
                                        popUpTo("scan") { inclusive = true }
                                    }
                                },
                                onClose = { nav.popBackStack() },
                            )
                        }
                        composable(
                            "pdf?url={url}&purpose={purpose}",
                            arguments = listOf(
                                navArgument("url") { type = NavType.StringType; defaultValue = "" },
                                navArgument("purpose") { type = NavType.StringType; nullable = true; defaultValue = null },
                            ),
                        ) { entry ->
                            PdfScreen(
                                url = entry.arguments?.getString("url").orEmpty(),
                                purpose = entry.arguments?.getString("purpose")?.ifBlank { null },
                                filter = c.urlFilter,
                                onClose = { nav.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.viewUrl()?.let { incomingUrl = it }
    }

    private fun Intent.viewUrl(): String? =
        if (action == Intent.ACTION_VIEW) data?.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString() else null
}
