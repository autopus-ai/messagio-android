package com.msgmcp.cdp

/**
 * Greedy, order-preserving batch cutting (x-sdk-guidance.split). Sizes are the UTF-8 byte
 * lengths of each item's compact JSON; [overhead] is the byte length of the envelope with an
 * empty batch array, so a body costs overhead + sizes + one comma per extra item.
 */
object BatchSplitter {
    data class Result(val chunks: List<List<Int>>, val oversize: List<Int>)

    fun split(sizes: List<Int>, maxItems: Int, maxBytes: Int, overhead: Int): Result {
        val chunks = ArrayList<List<Int>>()
        val oversize = ArrayList<Int>()
        var current = ArrayList<Int>()
        var used = overhead
        sizes.forEachIndexed { index, size ->
            // An item that cannot fit even alone would be rejected forever; drop it locally.
            if (overhead + size > maxBytes) {
                oversize.add(index)
                return@forEachIndexed
            }
            val extra = if (current.isEmpty()) size else size + 1
            if (current.size == maxItems || used + extra > maxBytes) {
                chunks.add(current)
                current = ArrayList()
                used = overhead
            }
            used += if (current.isEmpty()) size else size + 1
            current.add(index)
        }
        if (current.isNotEmpty()) chunks.add(current)
        return Result(chunks, oversize)
    }
}
