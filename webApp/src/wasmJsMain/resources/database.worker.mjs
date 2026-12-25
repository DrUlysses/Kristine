// Runs the library's SQLite database, kept in the browser's private storage, for SQLDelight's WebWorkerDriver
import sqlite3InitModule from "@sqlite.org/sqlite-wasm";

const LOCK_WAIT_MS = 3000;

const opened = open();

async function open() {
    const sqlite3 = await sqlite3InitModule();
    try {
        await holdLock();
        const pool = await sqlite3.installOpfsSAHPoolVfs({name: "kristine", directory: "/kristine"});
        return new pool.OpfsSAHPoolDb("/kristine.db");
    } catch (error) {
        // Another tab has it, or the browser stores nothing (a private window): the library lasts until the tab closes
        console.warn("The library isn't kept:", error);
        return new sqlite3.oo1.DB(":memory:");
    }
}

// Only one page can have the database open; one being reloaded lets go of it a moment later
function holdLock() {
    return new Promise((resolve, reject) => {
        navigator.locks.request("kristine.db", {signal: AbortSignal.timeout(LOCK_WAIT_MS)}, () => {
            resolve();
            return new Promise(() => {
            });
        }).catch(reject);
    });
}

const TRANSACTION = {
    begin_transaction: "BEGIN",
    end_transaction: "END",
    rollback_transaction: "ROLLBACK",
};

self.onmessage = async ({data: {id, action, sql, params}}) => {
    try {
        const db = await opened;
        const values = db.exec({
            sql: TRANSACTION[action] ?? sql,
            bind: params?.length ? params : undefined,
            rowMode: "array",
            returnValue: "resultRows",
        });
        postMessage({id, results: {values}});
    } catch (error) {
        postMessage({id, error: {name: error.name, message: error.message}});
    }
};
