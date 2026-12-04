package ir.arashzich.aram

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.ContactsContract
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.util.Locale

/** One page of Settings, opened from a row of the Settings tab. */
class SettingActivity : Activity() {
    private lateinit var store: Store
    private var section = STATUS
    private var allApps = false

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.setting)
        store = Store(this)
        section = intent.getIntExtra(SECTION, STATUS)
        findViewById<TextView>(R.id.title).setText(titles.getValue(section))
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        val content = findViewById<FrameLayout>(R.id.content)
        val page = layoutInflater.inflate(layouts.getValue(section), content, false)
        content.addView(page)
        when (section) {
            STATUS -> bindStatus()
            APPS -> bindApps()
            WORDS -> bindWords(page)
            CALM -> bindCalm()
            HISTORY -> choices(page.findViewById(R.id.keeps), listOf(7, 30, 90), { getString(R.string.days, it) },
                { store.historyDays }) { store.historyDays = it; Inbox.prune(this); Inbox.changed(this) }
                .also { bindBackup(page) }
            LANGUAGE -> choices(page.findViewById(R.id.languages), Lang.all, { getString(Lang.label(it)) },
                { Lang.current(this) }) { Lang.set(this, it) }
            REMOVE -> page.findViewById<View>(R.id.uninstall).setOnClickListener { uninstall() }
        }
    }

    override fun onResume() {
        super.onResume()
        when (section) {
            STATUS -> renderStatus()
            APPS -> renderApps()
            WORDS -> renderWords()
            LANGUAGE -> Inbox.changed(this)  // the shade's summary follows the new language
        }
    }

    // ---- status and setup

    private fun bindStatus() {
        findViewById<TextView>(R.id.command).text = Gate.adbCommand(this)
        findViewById<View>(R.id.copy).setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("adb", Gate.adbCommand(this)))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.step_listener).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<View>(R.id.step_overlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<View>(R.id.step_usage).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<View>(R.id.step_post).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (section == STATUS) renderStatus()
    }

    private fun renderStatus() {
        Gate.sync(this, store)
        val ready = Gate.ready(this)
        findViewById<TextView>(R.id.status_line).setText(if (ready) R.string.st_ready else R.string.st_needs)
        findViewById<TextView>(R.id.status_hint).setText(when {
            !ready -> R.string.setup_why
            store.on -> R.string.hint_on
            else -> R.string.hint_off
        })
        findViewById<View>(R.id.setup).visibility = if (ready) View.GONE else View.VISIBLE
        step(R.id.step_listener, R.string.step_listener, Gate.listening(this))
        step(R.id.step_overlay, R.string.step_overlay, Gate.canDraw(this))
        findViewById<View>(R.id.step_secure).visibility = if (Gate.canWrite(this)) View.GONE else View.VISIBLE
        findViewById<View>(R.id.step_post).visibility = if (Inbox.canPost(this)) View.GONE else View.VISIBLE
        findViewById<View>(R.id.step_usage).visibility = if (Opened.allowed(this)) View.GONE else View.VISIBLE
    }

    private fun step(id: Int, label: Int, done: Boolean) = findViewById<TextView>(id).apply {
        text = if (done) getString(R.string.step_done, getString(label)) else getString(label)
        isEnabled = !done
    }

    // ---- people and words

    private fun bindWords(page: View) {
        page.findViewById<View>(R.id.add_word).setOnClickListener { addWord() }
        choices(page.findViewById(R.id.dear_stays), listOf(8, 16, 30, 60), { getString(R.string.seconds, it) },
            { store.dearShowSeconds }) { store.dearShowSeconds = it }
        choices(page.findViewById(R.id.dear_reminds), listOf(0, 5, 15, 30, 60), {
            if (it == 0) getString(R.string.dear_off) else getString(R.string.digest_every, it)
        }, { store.dearRemindMin }) { store.dearRemindMin = it }
        choices(page.findViewById(R.id.dear_repeats), listOf(1, 2, 3), {
            resources.getQuantityString(R.plurals.dear_times, it, it)
        }, { store.dearRepeat }) { store.dearRepeat = it }
    }

    private fun renderWords() {
        val list = findViewById<LinearLayout>(R.id.words)
        list.removeAllViews()
        val words = store.words
        if (words.isEmpty()) {
            list.addView(hint(getString(R.string.words_empty)))
            return
        }
        // Dear people (with a color) first, then the rest; each by name.
        words.sortedWith(compareBy({ !it.dear }, { it.text.lowercase() })).forEachIndexed { i, w ->
            if (i > 0) list.addView(View(this).apply {
                setBackgroundColor(getColor(R.color.line))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(56)
                }
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                isClickable = true
                background = selectable()
                contentDescription = getString(R.string.dear_color)
                // A tap on the row picks the color; that is the one thing a row is for.
                setOnClickListener {
                    pickColor { picked ->
                        store.words = store.words.map { if (it == w) it.copy(color = picked) else it }
                        renderWords()
                    }
                }
            }
            // A round badge with the first letter: filled with their color, or a plain ring when they only float.
            row.addView(TextView(this).apply {
                text = w.text.trim().take(1).uppercase()
                textSize = 17f
                gravity = android.view.Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    if (w.color != null) setColor(w.color) else setStroke(dp(2), getColor(R.color.line))
                }
                setTextColor(if (w.color != null) android.graphics.Color.WHITE else getColor(R.color.ink_soft))
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16) }
            })
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@SettingActivity).apply {
                    text = w.text
                    textSize = 16f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(getColor(R.color.ink))
                })
                addView(TextView(this@SettingActivity).apply {
                    text = getString(R.string.word_sub, w.pkg?.let { label(it) } ?: getString(R.string.any_app),
                        getString(if (w.dear) R.string.word_dear else R.string.word_plain))
                    textSize = 13f
                    maxLines = 1
                    setTextColor(w.color ?: getColor(R.color.ink_soft))
                })
            })
            row.addView(TextView(this).apply {
                text = "✕"
                textSize = 15f
                gravity = android.view.Gravity.CENTER
                contentDescription = getString(R.string.remove)
                setTextColor(getColor(R.color.ink_soft))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener {
                    AlertDialog.Builder(this@SettingActivity)
                        .setMessage(getString(R.string.word_remove_ask, w.text))
                        .setPositiveButton(R.string.remove) { _, _ -> store.words = store.words - w; renderWords() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            })
            list.addView(row)
        }
    }

    private fun selectable() = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
        getDrawable(0).also { recycle() }
    }

    private var wordInput: EditText? = null  // the name field of the open add dialog, for the contact picker

    private fun addWord() {
        val launchable = launcherApps().toSet()
        val apps = listOf<String?>(null) + store.seen.filter { it != packageName && it in launchable }.sortedBy { label(it).lowercase() }
        val input = EditText(this).apply {
            wordInput = this
            setHint(R.string.word_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingActivity, android.R.layout.simple_spinner_dropdown_item,
                apps.map { it?.let { p -> label(p) } ?: getString(R.string.any_app) })
        }
        var color: Int? = null
        val colorRow = TextView(this).apply {
            textSize = 15f
            setPadding(dp(4), dp(14), dp(4), dp(10))
            fun show() {
                text = if (color == null) getString(R.string.dear_color_is, "○", getString(R.string.dear_none))
                    else getString(R.string.dear_color_is, "●", getString(DEAR_COLORS.first { it.first == color }.second))
                setTextColor(color ?: getColor(R.color.ink))
            }
            show()
            setOnClickListener { pickColor { color = it; show() } }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
            addView(TextView(this@SettingActivity).apply {
                setText(R.string.pick_contact)
                textSize = 15f
                setTextColor(getColor(R.color.accent))
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener {
                    runCatching {
                        startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI), CONTACT)
                    }
                }
            })
            addView(spinner)
            addView(colorRow)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.words_title)
            .setView(box)
            .setPositiveButton(R.string.add) { _, _ ->
                val text = input.text.toString().replace('\t', ' ').trim()
                if (text.isNotEmpty()) {
                    store.words = store.words + Word(text, apps[spinner.selectedItemPosition], color)
                    renderWords()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A person's color: none (only floats) or one of [DEAR_COLORS] (dear: colored card, stays, reminds). */
    private fun pickColor(done: (Int?) -> Unit) {
        val options = listOf<Pair<Int?, Int>>(null to R.string.dear_none) + DEAR_COLORS
        val labels = options.map { (c, name) ->
            SpannableString((if (c == null) "○   " else "●   ") + getString(name)).apply {
                if (c != null) setSpan(ForegroundColorSpan(c), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.dear_color)
            .setItems(labels.toTypedArray<CharSequence>()) { _, i -> done(options[i].first) }
            .show()
    }

    // ---- apps

    // Every real app (with a launcher icon): important first, then the busiest today, then by name.
    // Rows are built once; by default only apps the user set or that posted today are shown, the rest on search.
    // The names and icons of every app are slow to read: once, off the main thread; later visits only reorder.
    private var rows: List<AppRow>? = null
    private var loading = false

    private class AppRow(val tag: AppTag, val view: View, val refresh: () -> Unit)

    private fun bindApps() {
        val levels = Pages.levelNames.keys.toList()
        choices(findViewById(R.id.defaults), levels.indices.toList(), { getString(Pages.levelNames.getValue(levels[it])) },
            { levels.indexOf(store.defaultLevel) }) { store.defaultLevel = levels[it]; renderApps() }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = filterApps()
        })
        findViewById<TextView>(R.id.all_apps).setOnClickListener { allApps = !allApps; filterApps() }
    }

    private fun renderApps() {
        val list = findViewById<LinearLayout>(R.id.apps)
        val built = rows
        if (built == null) {
            if (loading) return
            loading = true
            list.addView(hint(getString(R.string.loading)).apply { tag = LOADING })
            Thread {
                val apps = launcherApps().filter { it != packageName }
                    .map { Triple(it, label(it), runCatching { packageManager.getApplicationIcon(it) }.getOrNull()) }
                runOnUiThread {
                    loading = false
                    if (isDestroyed) return@runOnUiThread
                    rows = apps.map { (pkg, name, icon) -> appRow(list, pkg, name, icon) }
                    renderApps()
                }
            }.start()
            return
        }
        list.removeAllViews()
        built.forEach { it.refresh() }
        built.sortedWith(compareBy<AppRow> { store.level(it.tag.pkg) != Level.IMPORTANT }
            .thenByDescending { store.today(it.tag.pkg) }.thenBy { it.tag.name })
            .forEach { list.addView(it.view) }
        list.addView(hint(getString(R.string.apps_quiet_today)))
        filterApps()
    }

    private fun filterApps() {
        val q = findViewById<EditText>(R.id.search).text.toString().trim().lowercase()
        val list = findViewById<LinearLayout>(R.id.apps)
        var shown = 0
        var total = 0
        var empty: View? = null
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            if (row.tag == LOADING) return
            val app = row.tag as? AppTag
            if (app == null) { empty = row; continue }
            val (pkg, name) = app
            total++
            val visible = when {
                q.isNotEmpty() -> name.contains(q)
                allApps -> true
                else -> store.isSet(pkg) || store.today(pkg) > 0
            }
            row.visibility = if (visible) View.VISIBLE else View.GONE
            if (visible) shown++
        }
        empty?.visibility = if (shown == 0 && q.isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.all_apps).apply {
            text = if (allApps) getString(R.string.fewer_apps) else getString(R.string.all_apps, total)
            visibility = if (q.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private data class AppTag(val pkg: String, val name: String)

    private fun appRow(parent: LinearLayout, pkg: String, name: String, icon: Drawable?): AppRow {
        val v = layoutInflater.inflate(R.layout.app_row, parent, false)
        val tag = AppTag(pkg, name.lowercase())
        v.tag = tag
        v.findViewById<ImageView>(R.id.icon).setImageDrawable(icon)
        v.findViewById<TextView>(R.id.name).text = name
        val count = v.findViewById<TextView>(R.id.count)
        val pill = v.findViewById<TextView>(R.id.level)
        fun show() {
            val n = store.today(pkg)
            count.text = if (n > 0) resources.getQuantityString(R.plurals.today, n, n) else ""
            val l = store.level(pkg)
            pill.setText(Pages.levelNames.getValue(l))
            pill.isSelected = l == Level.IMPORTANT
            pill.alpha = if (l == Level.SILENT || l == Level.SHADE) 0.6f else 1f
        }
        show()
        v.setOnClickListener {
            PopupMenu(this, pill).apply {
                Pages.levelNames.values.forEachIndexed { i, name -> menu.add(0, i, i, name) }
                menu.add(0, 99, 99, R.string.android_settings)
                setOnMenuItemClickListener { item ->
                    if (item.itemId == 99) {
                        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg))
                    } else {
                        store.setLevel(pkg, Pages.levelNames.keys.elementAt(item.itemId))
                        show()
                    }
                    true
                }
            }.show()
        }
        return AppRow(tag, v, ::show)
    }

    private fun launcherApps(): List<String> =
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.distinct()

    private fun label(pkg: String): String =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
            .getOrDefault(pkg)

    // ---- calm

    private fun bindCalm() {
        findViewById<Switch>(R.id.quiet_on).apply {
            isChecked = store.quietOn
            setOnCheckedChangeListener { _, on -> store.quietOn = on }
        }
        bindTime(R.id.quiet_from, { store.quietFrom }) { store.quietFrom = it }
        bindTime(R.id.quiet_to, { store.quietTo }) { store.quietTo = it }
        val gapLabels = mapOf(0 to R.string.gap_0, 60 to R.string.gap_60, 300 to R.string.gap_300)
        choices(findViewById(R.id.gaps), gapLabels.keys.toList(), { getString(gapLabels.getValue(it)) },
            { store.gapSeconds }) { store.gapSeconds = it }
        choices(findViewById(R.id.stays), listOf(4, 8, 12), { getString(R.string.seconds, it) },
            { store.showSeconds }) { store.showSeconds = it }
        bindDigest()
        findViewById<View>(R.id.test).setOnClickListener {
            if (!Gate.canDraw(this)) {
                Toast.makeText(this, R.string.need_setup, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Popup.show(this, "sample", getString(R.string.app_name), getString(R.string.test_title),
                getString(R.string.test_body), getDrawable(R.mipmap.ic_launcher), store.showSeconds) {}
        }
    }

    // Off by default: the summary follows the inbox. On: it changes only at these times, or every N minutes.
    private fun bindDigest() {
        val more = findViewById<View>(R.id.digest_more)
        findViewById<Switch>(R.id.digest_on).apply {
            isChecked = store.digestOn
            more.visibility = if (isChecked) View.VISIBLE else View.GONE
            setOnCheckedChangeListener { _, on ->
                Digest.set(this@SettingActivity, on)
                more.visibility = if (on) View.VISIBLE else View.GONE
            }
        }
        val row = findViewById<LinearLayout>(R.id.digest_times)
        fun times() {
            row.removeAllViews()
            store.digestTimes.forEachIndexed { i, t ->
                (layoutInflater.inflate(R.layout.chip, row, false) as TextView).apply {
                    text = clock(t)
                    setOnClickListener {
                        TimePickerDialog(this@SettingActivity, { _, h, m ->
                            store.digestTimes = store.digestTimes.toMutableList().also { it[i] = h * 60 + m }.distinct()
                            Digest.arm(this@SettingActivity)
                            times()
                        }, t / 60, t % 60, true).show()
                    }
                    row.addView(this)
                }
            }
        }
        times()
        val late = findViewById<View>(R.id.digest_late)
        fun mode() {
            row.visibility = if (store.digestEvery == 0) View.VISIBLE else View.GONE
            late.visibility = if (store.digestEvery == 0) View.GONE else View.VISIBLE
        }
        mode()
        choices(findViewById(R.id.digest_modes), listOf(0, 15, 30, 60), {
            when (it) {
                0 -> getString(R.string.digest_at)
                60 -> getString(R.string.digest_hourly)
                else -> getString(R.string.digest_every, it)
            }
        }, { store.digestEvery }) {
            store.digestEvery = it
            Digest.arm(this)
            mode()
        }
    }

    private fun clock(m: Int) = String.format(Locale.getDefault(), "%02d:%02d", m / 60, m % 60)

    private fun bindTime(id: Int, get: () -> Int, set: (Int) -> Unit) {
        val b = findViewById<TextView>(id)
        fun show() { b.text = clock(get()) }
        show()
        b.setOnClickListener {
            TimePickerDialog(this, { _, h, m -> set(h * 60 + m); show() }, get() / 60, get() % 60, true).show()
        }
    }

    // ---- backup: a JSON file through Android's file picker, so Aram needs no storage permission

    private fun bindBackup(page: View) {
        page.findViewById<View>(R.id.export_data).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "aram-backup-${LocalDate.now()}.json"), EXPORT)
        }
        page.findViewById<View>(R.id.import_data).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        if (requestCode == EXPORT) exportTo(uri) else if (requestCode == IMPORT) importFrom(uri)
        else if (requestCode == CONTACT) contactName(uri)?.let { name -> wordInput?.setText(name); wordInput?.setSelection(name.length) }
    }

    // The picker grants reading only the one picked contact, so Aram needs no contacts permission.
    private fun contactName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()?.replace('\t', ' ')?.trim()?.ifEmpty { null }

    private fun exportTo(uri: Uri) = Inbox.load({
        runCatching {
            val out = requireNotNull(contentResolver.openOutputStream(uri, "wt"))
            out.use { it.write(Backup.write(this).toByteArray()) }
        }
    }) { Toast.makeText(this, if (it.isSuccess) R.string.export_done else R.string.export_failed, Toast.LENGTH_LONG).show() }

    private fun importFrom(uri: Uri) = Inbox.load({
        runCatching { Backup.read(requireNotNull(contentResolver.openInputStream(uri)).use { it.readBytes().decodeToString() }) }
    }) { read ->
        val backup = read.getOrNull()
        if (backup == null) Toast.makeText(this, R.string.import_bad, Toast.LENGTH_LONG).show()
        else AlertDialog.Builder(this)
            .setTitle(R.string.import_title)
            .setMessage(getString(R.string.import_ask, String.format(Locale.getDefault(), "%d", backup.items.size)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.import_replace) { _, _ -> restore(backup) }
            .show()
    }

    private fun restore(backup: Backup.Data) = Inbox.load({ runCatching { Backup.restore(this, backup) } }) {
        Toast.makeText(this, if (it.isSuccess) R.string.import_done else R.string.import_failed, Toast.LENGTH_LONG).show()
        if (it.isSuccess) Lang.set(this, backup.language)
    }

    // ---- leaving: the one thing Aram changed on the phone goes back before Android removes it

    private fun uninstall() {
        Gate.setOn(this, store, false)
        val pkg = Uri.parse("package:$packageName")
        runCatching { startActivity(Intent(Intent.ACTION_DELETE, pkg)) }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) }
    }

    // ---- small parts

    private fun choices(row: LinearLayout, values: List<Int>, label: (Int) -> String, get: () -> Int, set: (Int) -> Unit) {
        val chips = values.map { value ->
            (layoutInflater.inflate(R.layout.chip, row, false) as TextView).apply { text = label(value); row.addView(this) }
        }
        fun select() = chips.forEachIndexed { i, chip -> chip.isSelected = values[i] == get() }
        select()
        chips.forEachIndexed { i, chip -> chip.setOnClickListener { set(values[i]); select() } }
    }

    private fun hint(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(getColor(R.color.ink_soft))
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** The colors a dear person can wear, with their names; clear on both the light and the dark card. */
        val DEAR_COLORS = listOf<Pair<Int?, Int>>(
            0xFFE53935.toInt() to R.string.color_red,
            0xFFD81B60.toInt() to R.string.color_pink,
            0xFF8E24AA.toInt() to R.string.color_purple,
            0xFF1E88E5.toInt() to R.string.color_blue,
            0xFF00ACC1.toInt() to R.string.color_teal,
            0xFF43A047.toInt() to R.string.color_green,
            0xFFFB8C00.toInt() to R.string.color_orange,
            0xFFFFB300.toInt() to R.string.color_gold,
        )
        const val SECTION = "section"
        const val STATUS = 0
        const val APPS = 1
        const val WORDS = 2
        const val CALM = 3
        const val HISTORY = 5
        const val REMOVE = 6
        const val LANGUAGE = 7
        private const val EXPORT = 2
        private const val IMPORT = 3
        private const val CONTACT = 4
        private const val LOADING = "loading"

        val titles = mapOf(
            STATUS to R.string.set_status, APPS to R.string.apps_title, WORDS to R.string.words_title,
            CALM to R.string.calm_title, HISTORY to R.string.set_history, LANGUAGE to R.string.set_language,
            REMOVE to R.string.remove_title,
        )
        private val layouts = mapOf(
            STATUS to R.layout.set_status, APPS to R.layout.set_apps, WORDS to R.layout.set_words,
            CALM to R.layout.set_calm, HISTORY to R.layout.set_history, LANGUAGE to R.layout.set_language,
            REMOVE to R.layout.set_remove,
        )
    }
}
