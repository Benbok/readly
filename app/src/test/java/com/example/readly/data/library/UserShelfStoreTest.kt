package com.example.readly.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UserShelfStoreTest {
    @Test fun singleShelfMembershipMovesItemAndEnforcesScope() {
        var state = UserShelfState()
        val (s1, sciFi) = state.createShelf(ShelfScope.BOOKS, "Фантастика", id = "s1")
        val (s2, classics) = s1.createShelf(ShelfScope.BOOKS, "Классика", id = "s2")
        val (s3, mangaShelf) = s2.createShelf(ShelfScope.COMICS_MANGA, "Фантастика", id = "s3")
        state = s3

        val bookKey = ShelfItemKey.book("b1")
        val mangaKey = ShelfItemKey.manga("m1")

        state = state.assignItem(bookKey, ShelfScope.BOOKS, sciFi.id)
        assertEquals(sciFi.id, state.shelfFor(bookKey, ShelfScope.BOOKS)?.id)
        assertEquals(setOf(bookKey), state.itemsOnShelf(sciFi.id, listOf(bookKey), ShelfScope.BOOKS))

        // Assigning to another shelf automatically removes it from the previous one.
        state = state.assignItem(bookKey, ShelfScope.BOOKS, classics.id)
        assertEquals(classics.id, state.shelfFor(bookKey, ShelfScope.BOOKS)?.id)
        assertTrue(state.itemsOnShelf(sciFi.id, listOf(bookKey), ShelfScope.BOOKS).isEmpty())

        // Cross-scope assignment is ignored.
        val unchanged = state.assignItem(bookKey, ShelfScope.BOOKS, mangaShelf.id)
        assertEquals(classics.id, unchanged.shelfFor(bookKey, ShelfScope.BOOKS)?.id)

        // Comics and folder manga share COMICS_MANGA shelves.
        val comicKey = ShelfItemKey.book("c1")
        state = state.assignItems(listOf(comicKey, mangaKey), ShelfScope.COMICS_MANGA, mangaShelf.id)
        assertEquals(
            setOf(comicKey, mangaKey),
            state.itemsOnShelf(mangaShelf.id, listOf(comicKey, mangaKey), ShelfScope.COMICS_MANGA),
        )
        assertEquals(2, state.countOnShelf(mangaShelf.id, listOf(comicKey, mangaKey), ShelfScope.COMICS_MANGA))
    }

    @Test fun unassignedTracksItemsWithoutValidShelfAndDeleteShelfPreservesCatalog() {
        var state = UserShelfState()
        val (s1, fav) = state.createShelf(ShelfScope.BOOKS, "Любимое", id = "s1")
        val b1 = ShelfItemKey.book("b1")
        val b2 = ShelfItemKey.book("b2")
        state = s1.assignItem(b1, ShelfScope.BOOKS, fav.id)

        assertEquals(setOf(b2), state.unassigned(listOf(b1, b2), ShelfScope.BOOKS))

        state = state.deleteShelf(fav.id)
        assertTrue(state.shelvesIn(ShelfScope.BOOKS).isEmpty())
        assertNull(state.shelfFor(b1, ShelfScope.BOOKS))
        assertEquals(setOf(b1, b2), state.unassigned(listOf(b1, b2), ShelfScope.BOOKS))
    }

    @Test fun validatesNamesIgnoringCaseExtraSpacesAndYo() {
        val (state, first) = UserShelfState().createShelf(ShelfScope.BOOKS, "  Сёстры   и  братья ", id = "s1")
        assertEquals("Сёстры и братья", first.name)

        val dupError = assertThrows(ShelfValidationException::class.java) {
            state.createShelf(ShelfScope.BOOKS, "сестры и братья", id = "s2")
        }
        assertEquals(ShelfNameError.DUPLICATE, dupError.reason)

        val emptyError = assertThrows(ShelfValidationException::class.java) {
            state.createShelf(ShelfScope.BOOKS, "   ", id = "s2")
        }
        assertEquals(ShelfNameError.EMPTY, emptyError.reason)

        val longError = assertThrows(ShelfValidationException::class.java) {
            state.createShelf(ShelfScope.BOOKS, "а".repeat(61), id = "s2")
        }
        assertEquals(ShelfNameError.TOO_LONG, longError.reason)

        // Same name is allowed in a different scope.
        val (withComics, comicsShelf) = state.createShelf(ShelfScope.COMICS_MANGA, "сестры и братья", id = "s3")
        assertEquals("сестры и братья", comicsShelf.name)

        // Renaming to self (different casing/yo) succeeds.
        val renamed = withComics.renameShelf(first.id, "СЕСТРЫ и братья")
        assertEquals("СЕСТРЫ и братья", renamed.shelfById(first.id)?.name)
    }

    @Test fun encodingRoundTripPreservesUnicodeAndDropsInvalidAssignments() {
        val (s1, booksShelf) = UserShelfState().createShelf(ShelfScope.BOOKS, "Полка | 1 📚", id = "s1")
        val (s2, visualShelf) = s1.createShelf(ShelfScope.COMICS_MANGA, "Тома", id = "s2")
        val original = s2
            .assignItem(ShelfItemKey.book("b1"), ShelfScope.BOOKS, booksShelf.id)
            .assignItem(ShelfItemKey.manga("m1"), ShelfScope.COMICS_MANGA, visualShelf.id)

        val restored = UserShelfState.decode(original.encode())
        assertEquals(original, restored)

        val encoder = java.util.Base64.getUrlEncoder().withoutPadding()
        val encoded = buildString {
            append("v1\n")
            append("S|s1|BOOKS|0|").append(encoder.encodeToString("One".encodeToByteArray())).append('\n')
            append("A|").append(encoder.encodeToString("book:1".encodeToByteArray())).append("|s1\n")
            append("A|").append(encoder.encodeToString("book:2".encodeToByteArray())).append("|missing\n")
            append("BADLINE\n")
        }
        val filtered = UserShelfState.decode(encoded)
        assertEquals(mapOf("book:1" to "s1"), filtered.assignments)
        assertTrue(UserShelfState.decode("corrupted").shelves.isEmpty())
    }

    @Test fun removingItemAssignmentCleansOnlyTargetItem() {
        val (s1, shelf) = UserShelfState().createShelf(ShelfScope.BOOKS, "Учёба", id = "s1")
        val b1 = ShelfItemKey.book("b1")
        val b2 = ShelfItemKey.book("b2")
        val assigned = s1.assignItems(listOf(b1, b2), ShelfScope.BOOKS, shelf.id)
        val afterRemove = assigned.removeItem(b1)

        assertNull(afterRemove.shelfFor(b1, ShelfScope.BOOKS))
        assertEquals(shelf.id, afterRemove.shelfFor(b2, ShelfScope.BOOKS)?.id)
    }
}
