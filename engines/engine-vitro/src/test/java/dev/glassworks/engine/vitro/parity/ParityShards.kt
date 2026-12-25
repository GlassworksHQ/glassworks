/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

/*
 * The harness and the TalkBack walk in ParityFiles.SHARDS shards of the selected cases, each a class of its own: Gradle
 * hands whole classes to its test processes, so CI's vitro-parity-generated draws them side by side on one runner.
 * They run only with -PvitroParityShards=true (build.gradle.kts); any other run has the whole tests. ParityShardTest
 * checks that there's a class for every shard.
 */
class VitroParityHarnessShard0Test : VitroParityHarnessTest() { override val shard = 0 }
class VitroParityHarnessShard1Test : VitroParityHarnessTest() { override val shard = 1 }
class VitroParityHarnessShard2Test : VitroParityHarnessTest() { override val shard = 2 }
class VitroA11yCorpusShard0Test : VitroA11yCorpusTest() { override val shard = 0 }
class VitroA11yCorpusShard1Test : VitroA11yCorpusTest() { override val shard = 1 }
class VitroA11yCorpusShard2Test : VitroA11yCorpusTest() { override val shard = 2 }
