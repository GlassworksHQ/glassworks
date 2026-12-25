/* SPDX-License-Identifier: MIT */
// As much of the SDK as the fixtures call, with its real signatures. Claim.teleport is not one: a method no SDK has.
package dev.glassworks.shard; public interface ShardContext { Claim getMicrophone(); Claim getSpeaker(); ShardCamera getCamera(); android.content.Context getAppContext(); FullScreenHost getFullScreen(); }
