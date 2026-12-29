package com.opdapk.core.data.pairing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.opdapk.core.data.token.TokenCipher

private val Context.gatewayDataStore: DataStore<Preferences> by preferencesDataStore(name = "gateway")

@Suppress("FunctionName")
fun DataStorePairingStore(context: Context, cipher: TokenCipher): PairingStore = DataStorePairingStore(context.gatewayDataStore, cipher)
