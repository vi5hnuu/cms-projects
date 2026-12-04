package com.example.shortener.codes;

import com.example.shortener.AppProperties;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The block allocator from article 215: this server claims IDs in blocks with one
 * UPDATE ... RETURNING and hands them out from memory. When 80% of a block is used, it
 * starts claiming the next one in the background, so creates rarely wait for the database.
 * A crash loses the rest of a block; the gap is harmless.
 */
@Component
public class IdBlocks {
    private final JdbcClient db;
    private final HighWaterMark highWater;
    private final int blockSize;

    private long next;        // next ID to hand out
    private long end;         // first ID after the current block
    private CompletableFuture<Long> nextBlock;

    @Autowired
    public IdBlocks(JdbcClient db, HighWaterMark highWater, AppProperties props) {
        this(db, highWater, props.idBlockSize());
    }

    IdBlocks(JdbcClient db, HighWaterMark highWater, int blockSize) {
        this.db = db;
        this.highWater = highWater;
        this.blockSize = blockSize;
    }

    public synchronized long next() {
        if (next == end) {
            long start = nextBlock != null ? nextBlock.join() : claim();
            nextBlock = null;
            next = start;
            end = start + blockSize;
        }
        long id = next++;
        if (nextBlock == null && end - next <= blockSize / 5) {   // 80% used: fetch the next block early
            nextBlock = CompletableFuture.supplyAsync(this::claim);
        }
        return id;
    }

    private long claim() {
        long start = db.sql("""
                UPDATE id_blocks SET next_id = next_id + :size WHERE name = 'links'
                RETURNING next_id - :size""")
                .param("size", blockSize)
                .query(Long.class).single();
        highWater.atLeast(start + blockSize);   // codes from this block are known here at once
        return start;
    }
}
