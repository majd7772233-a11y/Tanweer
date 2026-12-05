package com.magd.tanweer.data.simulations

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimulationAssetPathPolicyTest {
    @Test
    fun acceptsOnlyCatalogAndSimulationAssetPaths() {
        assertTrue(SimulationAssetPathPolicy.isAllowed("/catalog.json"))
        assertTrue(SimulationAssetPathPolicy.isAllowed("/simulations/v1.0.0/physics/buoyancy/index.html"))
        assertTrue(SimulationAssetPathPolicy.isAllowed("/simulations/v1.0.0/physics/buoyancy/thumbnail.png"))

        assertFalse(SimulationAssetPathPolicy.isAllowed("/"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("/api/v1/users"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("https://attacker.example/simulations/x"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("/simulations/../secrets"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("/simulations/%2e%2e/secrets"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("/simulations/physics/x/index.html?redirect=other"))
        assertFalse(SimulationAssetPathPolicy.isAllowed("/simulations/physics\\\\x/index.html"))
    }

    @Test
    fun acceptsOnlyBoundedSafeIdentifiers() {
        assertTrue(SimulationAssetPathPolicy.isSafeIdentifier("buoyancy-basics_2"))
        assertFalse(SimulationAssetPathPolicy.isSafeIdentifier("../buoyancy"))
        assertFalse(SimulationAssetPathPolicy.isSafeIdentifier("folder/name"))
        assertFalse(SimulationAssetPathPolicy.isSafeIdentifier(""))
    }
}
