package org.evvdroid

import android.util.Log
import java.io.File

/**
 * Saying emoji aloud.
 *
 * Eloquence is a legacy engine with an 8 bit character set and no notion of an
 * emoji, so an emoji has to be turned into words before the text reaches it.
 * What every emoji is called lives in [EmojiTable], which is generated from
 * Unicode's own data; this file is only how the text is walked and what is put
 * around a name.
 *
 * A user can override any of it from an emoji dictionary file, and that wins.
 */
object Emoji {

	private const val TAG = "evvdroid"

	/**
	 * The two variation selectors and the five skin tone modifiers. They say how
	 * an emoji is drawn rather than which one it is, so they are stepped over
	 * instead of matched: "thumbs up" covers the hand with any of the five tones
	 * on it, and the table needs one entry rather than five for it.
	 */
	private val IGNORED = setOf(
		0xFE0E, 0xFE0F,
		0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF
	)

	/**
	 * Symbols that are ordinary text unless U+FE0F follows and asks for the
	 * emoji: the copyright, registered and trade mark signs, and the squares and
	 * triangles that lists use as bullets. On their own they are left alone, so
	 * that "▪ Milk" is not "black small square Milk".
	 */
	private val TEXT_UNLESS_ASKED = setOf(
		0xA9, 0xAE, 0x2122, 0x25AA, 0x25AB, 0x25B6, 0x25C0, 0x25FB, 0x25FC
	)

	/**
	 * The marks inside a name that are there for the pause or the spelling and
	 * were never in the text, so no punctuation level should name them: "flag,
	 * India" is not "flag comma India". The keycaps' # and *, and the & that
	 * stands for a word, are left to be named.
	 */
	private val NAME_MARKS = Regex("""[,.!()'-]""")

	/** One emoji, as the code points it is made of, and what to say for it. */
	private class Entry(val points: IntArray, val spoken: String)

	/**
	 * The emoji that begin with a given code point, longest first, so that a
	 * sequence is preferred to the first of its parts: the rainbow flag before
	 * the white flag it starts with, and a family before the man in it.
	 */
	private val BY_FIRST: Map<Int, List<Entry>> by lazy {
		EmojiTable.NAMES.entries
			.map { Entry(pointsOf(it.key), NAME_MARKS.replace(it.value) { mark -> Punctuation.NAMED + mark.value }) }
			.groupBy { it.points[0] }
			.mapValues { (_, same) -> same.sortedByDescending { it.points.size } }
	}

	@Volatile
	private var userEmojiMap: Map<String, String> = emptyMap()

	/**
	 * Loads user-custom emoji mappings from [file] (UTF-8 encoded).
	 */
	fun loadUserEmoji(file: File) {
		if (!file.exists() || file.length() == 0L) {
			userEmojiMap = emptyMap()
			return
		}
		val map = mutableMapOf<String, String>()
		try {
			file.forEachLine(Charsets.UTF_8) { rawLine ->
				val line = rawLine.trim()
				if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachLine
				val split = line.indexOf('\t')
				if (split > 0) {
					val key = line.substring(0, split).trim()
					val rest = line.substring(split + 1).trim()
					val tab2 = rest.indexOf('\t')
					val say = (if (tab2 >= 0) rest.substring(0, tab2) else rest).trim()
					if (key.isNotEmpty() && say.isNotEmpty()) {
						map[key] = say
						// Also store without variation selector \uFE0F if present
						val cleanKey = key.replace("\uFE0F", "").replace("\uFE0E", "")
						if (cleanKey != key && cleanKey.isNotEmpty()) {
							map[cleanKey] = say
						}
					}
				}
			}
			userEmojiMap = map
			Log.i(TAG, "Loaded ${map.size} custom emoji mappings from ${file.name}")
		} catch (e: Exception) {
			Log.e(TAG, "Failed to load user emoji dictionary", e)
		}
	}

	/**
	 * [text] with every emoji said rather than sent, a space either side of a
	 * name so that it does not run into the word beside it.
	 *
	 * User overrides take precedence over the table. Marks inside a table name
	 * carry [Punctuation.NAMED], which [Punctuation.apply] takes back out.
	 */
	fun apply(text: String): String {
		if (text.isEmpty()) return text
		val userMap = userEmojiMap
		var out = text

		if (userMap.isNotEmpty()) {
			val sortedUserKeys = userMap.keys.sortedByDescending { it.length }
			for (key in sortedUserKeys) {
				if (out.contains(key)) {
					val say = userMap[key] ?: continue
					out = out.replace(key, " $say ")
				}
			}
		}

		// Nothing in the text starts an emoji, so the walk is not worth making.
		if (!hasEmojiCandidate(out)) return collapseSpaces(out)
		return collapseSpaces(replace(out))
	}

	private fun hasEmojiCandidate(text: String): Boolean {
		var at = 0
		while (at < text.length) {
			val point = text.codePointAt(at)
			if (point in BY_FIRST) return true
			at += Character.charCount(point)
		}
		return false
	}

	/** [text] with every emoji the table names said instead, in one pass.
	 *  Once over the text, not once per entry: there are 1912 entries, and
	 *  looking for each of them separately was 1912 scans of the same text. */
	private fun replace(text: String): String {
		val out = StringBuilder(text.length + 16)
		var at = 0
		while (at < text.length) {
			val point = text.codePointAt(at)
			if (point in IGNORED) {
				at += Character.charCount(point)
				continue
			}
			val found = match(text, at)
			if (found != null) {
				out.append(' ').append(found.spoken).append(' ')
				at = found.end
				continue
			}
			val next = at + Character.charCount(point)
			out.append(text, at, next)
			at = next
		}
		return out.toString()
	}

	/** What the emoji at [at] is called and where it ends, or nothing. */
	private fun match(text: String, at: Int): Found? {
		val same = BY_FIRST[text.codePointAt(at)] ?: return null
		for (entry in same) {
			val end = endsAt(text, at, entry.points)
			if (end < 0) continue
			if (entry.points.size == 1 && entry.points[0] in TEXT_UNLESS_ASKED &&
				text.getOrNull(end) != '\uFE0F'
			) continue
			return Found(entry.spoken, end)
		}
		return null
	}

	private class Found(val spoken: String, val end: Int)

	/** Where [points] read from [at] end, or -1 when they are not there. */
	private fun endsAt(text: String, at: Int, points: IntArray): Int {
		var i = at
		for (want in points) {
			while (i < text.length && text.codePointAt(i) in IGNORED) {
				i += Character.charCount(text.codePointAt(i))
			}
			if (i >= text.length) return -1
			val point = text.codePointAt(i)
			if (point != want) return -1
			i += Character.charCount(point)
		}
		return i
	}

	private fun pointsOf(key: String): IntArray {
		val out = IntArray(key.length)
		var count = 0
		var at = 0
		while (at < key.length) {
			val point = key.codePointAt(at)
			out[count++] = point
			at += Character.charCount(point)
		}
		return out.copyOf(count)
	}

	private fun collapseSpaces(text: String): String = SPACES.replace(text, " ")

	private val SPACES = Regex("""[ \t]+""")
}
