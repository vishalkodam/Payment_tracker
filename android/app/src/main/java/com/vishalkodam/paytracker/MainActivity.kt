package com.vishalkodam.paytracker

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var codeInput: EditText
    private lateinit var connectBtn: Button
    private lateinit var status: TextView
    private lateinit var preview: TextView
    private lateinit var addWidgetBtn: Button
    private lateinit var disconnectBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        codeInput = findViewById(R.id.code)
        connectBtn = findViewById(R.id.connect)
        status = findViewById(R.id.status)
        preview = findViewById(R.id.preview)
        addWidgetBtn = findViewById(R.id.addWidget)
        disconnectBtn = findViewById(R.id.disconnect)

        connectBtn.setOnClickListener { connect(codeInput.text.toString()) }
        findViewById<Button>(R.id.openSite).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WidgetData.TRACKER_URL)))
        }
        addWidgetBtn.setOnClickListener { pinWidget() }
        disconnectBtn.setOnClickListener {
            WidgetData.disconnect(this)
            PaymentWidget.updateAll(this)
            show()
            status.text = "Disconnected."
        }

        handleLink(intent)
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    private fun handleLink(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme == "paytracker") {
            val code = data.getQueryParameter("code") ?: return
            codeInput.setText(code)
            connect(code)
        }
    }

    private fun connect(raw: String) {
        val code = WidgetData.normalize(raw)
        if (code.length < 8) {
            status.text = "Enter the code shown on the website."
            return
        }
        connectBtn.isEnabled = false
        status.text = "Connecting…"
        Thread {
            val msg = try {
                WidgetData.refresh(this, code)
                null
            } catch (e: WidgetData.BadCode) {
                e.message
            } catch (e: Exception) {
                "Couldn't connect. Check your internet and try again."
            }
            runOnUiThread {
                connectBtn.isEnabled = true
                if (msg == null) {
                    PaymentWidget.updateAll(this)
                    show()
                    status.text = "Connected! Now add the widget to your home screen."
                } else {
                    status.text = msg
                }
            }
        }.start()
    }

    private fun show() {
        val connected = WidgetData.code(this) != null
        disconnectBtn.visibility = if (connected) View.VISIBLE else View.GONE
        addWidgetBtn.visibility = if (connected) View.VISIBLE else View.GONE
        val s = WidgetData.cached(this)
        preview.text = if (!connected || s == null) {
            ""
        } else if (s.payments.isEmpty()) {
            "No upcoming payments."
        } else {
            s.payments.take(4).joinToString("\n") {
                "${it.name} — ${WidgetData.money(it.amount)} — ${WidgetData.shortDate(it.due)} (${WidgetData.whenText(it)})"
            }
        }
        if (connected && codeInput.text.isEmpty()) codeInput.setText(WidgetData.code(this))
    }

    private fun pinWidget() {
        val mgr = getSystemService(AppWidgetManager::class.java)
        if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
            mgr.requestPinAppWidget(ComponentName(this, PaymentWidget::class.java), null, null)
        } else {
            status.text = "Long-press your home screen, tap Widgets, and find Payment Tracker."
        }
    }
}
