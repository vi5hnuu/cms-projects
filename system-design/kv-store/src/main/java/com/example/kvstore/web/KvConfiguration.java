package com.example.kvstore.web;

import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.node.KvNode;
import com.example.kvstore.node.NodeSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.util.List;

/** Builds this process's {@link KvNode} with an HTTP transport to the other nodes. */
@Configuration
public class KvConfiguration {

    @Bean(destroyMethod = "close")
    KvNode kvNode(KvProperties p, RestClient.Builder restClient) {
        List<NodeInfo> cluster = p.cluster().stream().map(NodeInfo::parse).toList();
        NodeSettings settings = new NodeSettings(p.nodeId(), p.dataDir(), p.vnodes(), p.replicas(), p.writeTimeout(),
                p.readTimeout(), p.rpcTimeout(), p.gossipIntervalMs(), p.phiThreshold(), p.merkleDepth(),
                p.vvKeyPattern(), p.tombstoneGrace(), p.syncEveryWrite(), System.nanoTime());
        return new KvNode(settings, cluster, new HttpTransport(restClient, p.rpcTimeout()), Clock.systemUTC());
    }
}
