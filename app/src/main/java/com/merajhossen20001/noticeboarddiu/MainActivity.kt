package com.merajhossen20001.noticeboarddiu

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager

import android.content.ComponentName
import android.content.Context
import android.content.Intent

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.Toast

import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity


class MainActivity : AppCompatActivity() {

    companion object {
        private const val HOME_PAGE = "https://noticeboard.diu.edu.bd/"
        private const val PREFS = "kiosk_prefs"
        private const val KEY_LAST_URL = "last_url"
        private const val KEY_EXITED = "exited_by_pw"
        private const val PASSWORD = "18268" // change me
    }

    private lateinit var webView: WebView
    private lateinit var dpm: DevicePolicyManager
    private lateinit var compName: ComponentName

    private var needsReloadAfterReconnect = false

    private var exitingByPassword = false
    private val reloadHandler = Handler(Looper.getMainLooper())
    private val reloadRunnable = object : Runnable {
        override fun run() {
            webView.reload()
            reloadHandler.postDelayed(this, 30 * 60 * 1000) // every 5 minutes
        }
    }

    private lateinit var connectivityManager: ConnectivityManager
    // 2) REPLACE your current networkCallback with this:
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {

        override fun onLost(network: Network) {
            super.onLost(network)
            // We lost connectivity; when it returns, we should reload
            needsReloadAfterReconnect = true
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            super.onCapabilitiesChanged(network, caps)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (hasInternet && isValidated && needsReloadAfterReconnect) {
                needsReloadAfterReconnect = false
                runOnUiThread { forceReloadLastUrl() }
            }
        }
    }


    // 3) ADD this helper anywhere in the class:
    private fun forceReloadLastUrl() {
        val lastUrl = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_URL, HOME_PAGE) ?: HOME_PAGE
        // Important: stop current load and force a fresh navigation
        webView.stopLoading()
        // webView.clearCache(true) // uncomment if you want a hard refresh
        webView.loadUrl(lastUrl)
    }


    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Device policy manager
        dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        compName = ComponentName(this, MyDeviceAdminReceiver::class.java)

        webView = findViewById(R.id.webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
        }


        webView.webChromeClient = WebChromeClient()
        webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                // keep navigation inside the WebView
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // save last visited URL
                getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_URL, url)
                    .apply()
            }


            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    needsReloadAfterReconnect = true
                }
            }



        }

        // JS bridge (optional) - webpage can call Android.requestExit()
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun requestExit() {
                runOnUiThread { showExitDialog() }
            }
        }, "Android")

        webView.requestFocus()

        // restore last url or load home
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_EXITED, false)) {
            prefs.edit().remove(KEY_LAST_URL).putBoolean(KEY_EXITED, false).apply()
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            val last = prefs.getString(KEY_LAST_URL, null)
            webView.loadUrl(last ?: HOME_PAGE)
        }

        // modern back handling
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val current = webView.url ?: HOME_PAGE
                if (isAtRoot(current)) {
                    showExitDialog()
                } else if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        // Try to enter kiosk/lock task if possible
        startKioskIfPossible()
    }

    private fun startKioskIfPossible() {
        try {
            if (dpm.isDeviceOwnerApp(packageName)) {
                // Whitelist this package and start lock task (silent)
                dpm.setLockTaskPackages(compName, arrayOf(packageName))
                startLockTask()
                Toast.makeText(this, "Kiosk (device-owner) active", Toast.LENGTH_SHORT).show()
            } else if (dpm.isAdminActive(compName)) {
                // Device admin but not device owner: startLockTask -> screen pinning behavior
                startLockTask()
                Toast.makeText(this, "Kiosk (screen pin) active", Toast.LENGTH_SHORT).show()
            } else {
                // not device admin - nothing to do automatically
                // you can provision device owner via adb (see instructions below)
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            Toast.makeText(this, "Unable to start kiosk: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_URL, webView.url ?: HOME_PAGE)
            .apply()
    }


    // --- REPLACE/ADD: onStart ---
    // 4) In onStart(), CHANGE registration to default callback (better signal)
// Replace your existing register code with:
    override fun onStart() {
        super.onStart()
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Default network of the device (TV) — fires when internet becomes truly usable
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
        } else {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(request, networkCallback)
        }

        // keep your periodic reload if you want:
        reloadHandler.postDelayed(reloadRunnable, 30 * 60 * 1000) // every 30 minutes
    }

    // 5) Inside your WebViewClient, MARK reload-needed when main frame fails.
// Add this override to the WebViewClient you already set:





    override fun onStop() {
        super.onStop()
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (c: Exception) {
            // ignore if already unregistered
        }
        reloadHandler.removeCallbacks(reloadRunnable)
        // If the user didn't exit using the password, restart activity after short delay
        // (This is optional and conservative — device-owner lockTask usually prevents leaving.)
        if (!exitingByPassword) {
            Handler(Looper.getMainLooper()).postDelayed({
                val intent = Intent(this, MainActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                startActivity(intent)
            }, 1000)
        }
    }

    private fun isAtRoot(url: String): Boolean {
        return try {
            val cur = Uri.parse(url)
            val home = Uri.parse(HOME_PAGE)
            val sameHost = cur.host.equals(home.host, ignoreCase = true)
            val curPath = cur.path ?: "/"
            val isRootPath = curPath == "/" || curPath.isEmpty()
            sameHost && isRootPath
        } catch (t: Throwable) {
            url.removeSuffix("/") == HOME_PAGE.removeSuffix("/")
        }
    }



    // --- ADD: internet check helper ---
    @RequiresApi(Build.VERSION_CODES.M)
    private fun isInternetAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }



    private fun showExitDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        AlertDialog.Builder(this)
            .setTitle("Exit Kiosk Mode")
            .setMessage("Enter password to exit:")
            .setView(input)
            .setPositiveButton("OK") { dialog, _ ->
                if (input.text.toString() == PASSWORD) {
                    // mark exit and stop kiosk if needed
                    exitingByPassword = true
                    getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_EXITED, true).apply()

                    stopKioskIfNeeded()
                    try {
                        connectivityManager.unregisterNetworkCallback(networkCallback)
                    } catch (_: Exception) {
                        // ignore if already unregistered
                    }
                    finishAffinity()
                } else {
                    Toast.makeText(this, "Wrong password", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun stopKioskIfNeeded() {
        try {
            stopLockTask()
        } catch (t: Throwable) {
            t.printStackTrace()
        }
        try {
            if (dpm.isDeviceOwnerApp(packageName)) {
                // remove whitelist
                dpm.setLockTaskPackages(compName, arrayOf())
            }
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

}

