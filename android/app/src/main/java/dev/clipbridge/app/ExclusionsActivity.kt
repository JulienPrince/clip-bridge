package dev.clipbridge.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView

class ExclusionsActivity : Activity() {
    private class App(val info: ResolveInfo, val name: String) { val id: String = info.activityInfo.packageName }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.exclusions)
        findViewById<View>(R.id.root).padForSystemBars()
        val store = PairingStore(this)
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { App(it, it.loadLabel(packageManager).toString()) }.distinctBy { it.id }.filter { it.id != packageName }
            .sortedWith(compareBy({ !store.isExcluded(it.id) }, { it.name.lowercase() }))
        val adapter = object : ArrayAdapter<App>(this, R.layout.app_row, R.id.name, apps) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = super.getView(position, convertView, parent).also {
                val app = apps[position]
                it.findViewById<TextView>(R.id.name).text = app.name
                it.findViewById<ImageView>(R.id.icon).setImageDrawable(app.info.loadIcon(packageManager))
                it.findViewById<CheckBox>(R.id.check).isChecked = store.isExcluded(app.id)
            }
        }
        findViewById<ListView>(R.id.list).apply {
            this.adapter = adapter
            setOnItemClickListener { _, _, position, _ ->
                val id = apps[position].id
                store.setExcluded(id, !store.isExcluded(id))
                adapter.notifyDataSetChanged()
            }
        }
    }
}
