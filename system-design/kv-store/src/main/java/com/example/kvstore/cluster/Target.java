package com.example.kvstore.cluster;

import com.example.kvstore.model.NodeInfo;

/** Where one copy of a write goes: a home replica (hintFor null), or a fallback holding it for hintFor. */
public record Target(NodeInfo node, String hintFor) {
}
