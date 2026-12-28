package com.lumen.app.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudRestorePlannerTest {

    private val ana = "11111111-1111-4111-8111-111111111111"
    private val bia = "22222222-2222-4222-8222-222222222222"
    private val carla = "33333333-3333-4333-8333-333333333333"

    private fun profile(
        id: String,
        name: String,
        deleted: Boolean = false,
    ): CloudRecord = CloudRecord(
        ref = CloudItemRef(CloudItemKind.PROFILE, id),
        updatedAt = 100L,
        deleted = deleted,
        payload = if (deleted) null else CloudPayload.ProfileName(name),
    )

    @Test
    fun mantemOrdemENormalizaNomesValidos() {
        val list = CloudRestorePlanner.candidates(
            listOf(
                profile(ana, "  Ana   Maria "),
                profile(bia, "Bia"),
                profile(carla, "Carla"),
            ),
        )
        assertEquals(
            listOf(
                CloudRestoreCandidate(ana, "Ana Maria"),
                CloudRestoreCandidate(bia, "Bia"),
                CloudRestoreCandidate(carla, "Carla"),
            ),
            list,
        )
    }

    @Test
    fun ignoraTombstonesItensQueNaoSaoPerfilEPayloadInvalido() {
        val list = CloudRestorePlanner.candidates(
            listOf(
                profile(ana, "Ana", deleted = true),
                CloudRecord(
                    ref = CloudItemRef(CloudItemKind.PROFILE, bia),
                    updatedAt = 100L,
                    deleted = false,
                    payload = CloudPayload.Preference("pt"),
                ),
                CloudRecord(
                    ref = CloudItemRef(CloudItemKind.SAVED, carla),
                    updatedAt = 100L,
                    deleted = false,
                    payload = CloudPayload.ProfileName("Carla"),
                ),
                profile("nao-e-uuid", "Sem UUID"),
                profile(carla, "Carla"),
            ),
        )
        assertEquals(listOf(CloudRestoreCandidate(carla, "Carla")), list)
    }

    @Test
    fun ignoraNomesInvalidosEVazios() {
        val list = CloudRestorePlanner.candidates(
            listOf(
                profile(ana, "   "),
                profile(bia, "B".repeat(21)),
                profile(carla, "Carla"),
            ),
        )
        assertEquals(listOf(CloudRestoreCandidate(carla, "Carla")), list)
    }

    @Test
    fun ignoraPerfisQueJaExistemNesteAparelhoEDuplicados() {
        val list = CloudRestorePlanner.candidates(
            listOf(
                profile(ana, "Ana"),
                profile(ana, "Ana"),
                profile(bia, "Bia"),
                profile(carla, "Carla"),
            ),
            localIds = setOf(bia),
        )
        assertEquals(
            listOf(
                CloudRestoreCandidate(ana, "Ana"),
                CloudRestoreCandidate(carla, "Carla"),
            ),
            list,
        )
    }
}
