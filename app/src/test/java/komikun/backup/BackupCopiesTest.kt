package komikun.backup

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.canonicalizeHitomiBackupManga
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.model.TrackDate
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import kotlin.time.Instant

/**
 * The backup model copy helpers are hand-maintained field lists. A field added to a model but not
 * to a copier would silently reset to its default and be lost on merge, force-push or coalescing.
 * These tests populate every field of the current models with a distinct non-default value through
 * reflection, run each copier, and compare every field. A future field is populated automatically
 * when its type is supported, and an unsupported type fails the test instead of being skipped.
 */
@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
class BackupCopiesTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical = "https://hitomi.la/galleries/123.html"
    private val legacyUrl = "/doujinshi/slug-123.html"

    @Test
    fun `copyForMutation preserves every current backup model field`() {
        val manga = populated(BackupManga())
        val mangaCopy = manga.copyForMutation()

        assertNotSame(manga, mangaCopy)
        assertCopiedFieldsPreserved(manga, mangaCopy)
        assertNotSame(manga.memo, mangaCopy.memo)

        val chapter = populated(BackupChapter())
        val chapterCopy = chapter.copyForMutation()

        assertNotSame(chapter, chapterCopy)
        assertCopiedFieldsPreserved(chapter, chapterCopy)
        assertNotSame(chapter.memo, chapterCopy.memo)
        assertNotSame(chapter.scanlators, chapterCopy.scanlators)

        val category = populated(BackupCategory())
        val categoryCopy = category.copyForMutation()

        assertNotSame(category, categoryCopy)
        assertCopiedFieldsPreserved(category, categoryCopy)
    }

    @Test
    fun `shallow normalized hitomi copy preserves every backup manga field`() {
        val legacy = populated(BackupManga()).apply {
            source = HitomiIdentity.OLD_SOURCE_ID
            url = legacyUrl
        }

        val copy = canonicalizeHitomiBackupManga(legacy)

        assertNotSame(legacy, copy)
        assertEquals(delegated, copy.source)
        assertEquals(canonical, copy.url)
        assertCopiedFieldsPreserved(
            legacy,
            copy,
            ignored = setOf("source", "url"),
            overrides = mapOf("source" to delegated, "url" to canonical),
        )
        // The duplicate-free singleton fast path is shallow: list references are shared.
        assertSame(legacy.chapters, copy.chapters)
        assertSame(legacy.history, copy.history)
        // The input is untouched.
        assertEquals(HitomiIdentity.OLD_SOURCE_ID, legacy.source)
        assertEquals(legacyUrl, legacy.url)
    }

    @Test
    fun `merged copy and chapter merge copy preserve every field`() {
        val manga = populated(BackupManga()).apply {
            source = delegated
            url = canonical
            val category = categories.single()
            // Force the singleton internal-duplicate folding path (mergedCopy / copyForMerge).
            categories = listOf(category, category)
        }
        val category = manga.categories.first()

        val folded = canonicalizeHitomiBackupManga(manga)

        assertNotSame(manga, folded)
        assertEquals(delegated, folded.source)
        assertEquals(canonical, folded.url)
        assertCopiedFieldsPreserved(
            manga,
            folded,
            overrides = mapOf("categories" to listOf(category)),
        )
        assertEquals(1, folded.chapters.size)
        val originalChapter = manga.chapters.single()
        val copiedChapter = folded.chapters.single()
        assertNotSame(originalChapter, copiedChapter)
        assertCopiedFieldsPreserved(originalChapter, copiedChapter)
        // The input and its children are untouched.
        assertEquals(listOf(category, category), manga.categories)
        assertEquals(1, manga.chapters.size)
    }

    private fun <T : Any> populated(instance: T): T {
        populateFields(instance, instance.javaClass.simpleName, 0)
        return instance
    }

    private fun populateFields(instance: Any, path: String, depth: Int) {
        propertyFields(instance.javaClass).forEach { (name, field) ->
            field.set(instance, sampleFor(field.genericType, "$path.$name", depth + 1))
        }
    }

    private fun sampleFor(type: Type, path: String, depth: Int): Any? {
        return when (type) {
            is Class<*> -> {
                val cls = boxed(type)
                when {
                    cls == String::class.java -> "sample:$path"
                    cls == java.lang.Long::class.java -> uniqueInt(path).toLong() * 100L + 7L
                    cls == java.lang.Integer::class.java -> uniqueInt(path)
                    cls == java.lang.Short::class.java -> uniqueInt(path).toShort()
                    cls == java.lang.Byte::class.java -> uniqueInt(path).toByte()
                    cls == java.lang.Float::class.java -> uniqueInt(path).toFloat() + 0.5f
                    cls == java.lang.Double::class.java -> uniqueInt(path).toDouble() + 0.25
                    cls == java.lang.Boolean::class.java -> true
                    cls == java.lang.Character::class.java -> 'x'
                    cls == ByteArray::class.java -> byteArrayOf(1, 2, uniqueInt(path).toByte())
                    cls.isEnum -> cls.enumConstants?.lastOrNull()
                        ?: error("enum $cls has no constants ($path)")
                    cls == Any::class.java -> "sample:$path"
                    cls == TrackDate::class.java -> if (uniqueInt(path) % 2 == 0) {
                        TrackDate.Day(LocalDate.fromEpochDays(uniqueInt(path) % 20_000))
                    } else {
                        TrackDate.Moment(Instant.fromEpochMilliseconds(uniqueInt(path).toLong() * 1000L))
                    }
                    cls == LocalDate::class.java -> LocalDate.fromEpochDays(uniqueInt(path) % 20_000)
                    cls == Instant::class.java -> Instant.fromEpochMilliseconds(uniqueInt(path).toLong() * 1000L)
                    depth > 6 -> error("recursive model type $cls at $path")
                    else -> instantiate(cls, path, depth)
                }
            }

            is ParameterizedType -> {
                val raw = type.rawType as Class<*>
                val arguments = type.actualTypeArguments
                when {
                    List::class.java.isAssignableFrom(raw) -> {
                        val element = sampleFor(arguments[0], "$path[0]", depth + 1)
                        listOf(element)
                    }

                    Set::class.java.isAssignableFrom(raw) -> {
                        val element = sampleFor(arguments[0], "$path[0]", depth + 1)
                        linkedSetOf(element)
                    }

                    Map::class.java.isAssignableFrom(raw) -> {
                        val key = sampleFor(arguments[0], "$path.key", depth + 1)
                        val value = sampleFor(arguments[1], "$path.value", depth + 1)
                        linkedMapOf(key to value)
                    }

                    else -> error("unsupported generic type $type at $path")
                }
            }

            else -> error("unsupported field type $type at $path")
        }
    }

    private fun instantiate(cls: Class<*>, path: String, depth: Int): Any {
        val noArg = cls.declaredConstructors.firstOrNull { constructor ->
            constructor.parameterCount == 0 && !constructor.isSynthetic
        }
        if (noArg != null) {
            noArg.isAccessible = true
            val instance = noArg.newInstance()
            populateFields(instance, "$path#", depth + 1)
            return instance
        }
        val constructor = cls.declaredConstructors
            .filterNot { it.isSynthetic }
            .filterNot { constructor ->
                constructor.parameterTypes.any {
                    it.name.endsWith("ConstructorMarker")
                }
            }
            .minByOrNull { it.parameterCount }
            ?: error("no usable constructor for $cls at $path")
        constructor.isAccessible = true
        val arguments = constructor.parameters.mapIndexed { index, parameter ->
            sampleFor(
                parameter.parameterizedType,
                "$path.${parameter.name ?: index}",
                depth + 1,
            )
        }.toTypedArray()
        return constructor.newInstance(*arguments)
    }

    private fun boxed(type: Class<*>): Class<*> = when (type) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        java.lang.Integer.TYPE -> java.lang.Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        else -> type
    }

    private fun uniqueInt(path: String): Int = Math.floorMod(path.hashCode(), 100_000) + 1

    private fun propertyFields(type: Class<*>): Map<String, Field> {
        val fields = LinkedHashMap<String, Field>()
        type.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
            .forEach { field ->
                field.isAccessible = true
                fields[field.name] = field
            }
        return fields
    }

    private fun assertCopiedFieldsPreserved(
        original: Any,
        copy: Any,
        ignored: Set<String> = emptySet(),
        overrides: Map<String, Any?> = emptyMap(),
    ) {
        val originalFields = propertyFields(original.javaClass)
        val copyFields = propertyFields(copy.javaClass)
        assertEquals(originalFields.keys, copyFields.keys)
        for ((name, field) in originalFields) {
            if (name in ignored) continue
            val expected = if (name in overrides) overrides[name] else field.get(original)
            val actual = copyFields.getValue(name).get(copy)
            assertValueEquivalent(name, expected, actual)
        }
    }

    private fun assertValueEquivalent(path: String, expected: Any?, actual: Any?) {
        when {
            expected is ByteArray && actual is ByteArray -> assertArrayEquals(expected, actual, path)
            expected is List<*> && actual is List<*> -> {
                assertEquals(expected.size, actual.size, "$path.size")
                expected.indices.forEach { index ->
                    assertValueEquivalent("$path[$index]", expected[index], actual[index])
                }
            }

            expected is Map<*, *> && actual is Map<*, *> -> {
                assertEquals(expected.keys, actual.keys, "$path.keys")
                expected.forEach { (key, value) ->
                    assertValueEquivalent("$path[$key]", value, actual[key])
                }
            }

            expected is BackupManga && actual is BackupManga ->
                assertCopiedFieldsPreserved(expected, actual, ignored = emptySet(), overrides = emptyMap())

            expected is BackupChapter && actual is BackupChapter ->
                assertCopiedFieldsPreserved(expected, actual, ignored = emptySet(), overrides = emptyMap())

            expected is BackupCategory && actual is BackupCategory ->
                assertCopiedFieldsPreserved(expected, actual, ignored = emptySet(), overrides = emptyMap())

            else -> assertEquals(expected, actual, path)
        }
    }
}
