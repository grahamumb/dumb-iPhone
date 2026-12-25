package com.wisephone

import android.content.Context
import com.wisephone.apps.AppsRepository
import com.wisephone.apps.ManualAppInstaller
import com.wisephone.claude.ClaudeClient
import com.wisephone.data.AppDatabase
import com.wisephone.data.SecretStore
import com.wisephone.data.SettingsRepository
import com.wisephone.search.PageInfoFetcher
import com.wisephone.search.SearchRepository
import com.wisephone.search.UrlFilter
import com.wisephone.settings.PolicyChanges

/**
 * Manual dependency injection: every long-lived object is created once here.
 * ViewModels get what they need from this container (see MainActivity).
 */
class AppContainer(context: Context) {
    val db = AppDatabase.create(context)
    val secrets = SecretStore(context)
    val settings = SettingsRepository(context)

    val claude = ClaudeClient(
        apiKey = { secrets.get(SecretStore.Key.ANTHROPIC_API_KEY) },
        model = { settings.current().model },
    )

    val urlFilter = UrlFilter(settings, db.filterDecisions(), db.blockLog(), claude, PageInfoFetcher())
    val search = SearchRepository(claude, db.searchHistory())
    val policyChanges = PolicyChanges(settings, db.filterDecisions())

    // Swap for a ManageEngine API implementation once docs/manageengine-api.md is confirmed.
    val apps = AppsRepository(claude, db.appRequests(), settings, ManualAppInstaller(context))
}
