package com.judev.fipperai

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_prefs")

class DataStoreManager(private val context: Context) {
    companion object {
        val USERNAME_KEY = stringPreferencesKey("username")
        val PASSWORD_KEY = stringPreferencesKey("password")
        val LOGGED_IN_USER = stringPreferencesKey("logged_in_user")
    }

    suspend fun saveUser(username: String, password: String) {
        context.dataStore.edit { preferences ->
            preferences[USERNAME_KEY] = username
            preferences[PASSWORD_KEY] = password
        }
    }

    suspend fun setLoggedInUser(username: String?) {
        context.dataStore.edit { preferences ->
            if (username == null) {
                preferences.remove(LOGGED_IN_USER)
            } else {
                preferences[LOGGED_IN_USER] = username
            }
        }
    }

    val loggedInUser: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[LOGGED_IN_USER]
    }

    val savedUsername: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[USERNAME_KEY]
    }

    val savedPassword: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[PASSWORD_KEY]
    }
}
