package com.example.c001apk.ui.message

import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView

/** Profile header lives outside this list: update must precede feed/follow/fan statistics. */
internal fun sidebarContentAdapter(
    header: RecyclerView.Adapter<*>,
    update: RecyclerView.Adapter<*>,
    stats: RecyclerView.Adapter<*>,
    menu: RecyclerView.Adapter<*>,
    notices: RecyclerView.Adapter<*>,
): ConcatAdapter = ConcatAdapter(header, update, stats, menu, notices)
