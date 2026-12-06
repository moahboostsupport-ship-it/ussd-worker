package ke.bingwatech.worker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * [WORKER-OFFLINE 2026-12-06] the queue lives on the phone, so the app keeps working with
 * no network at all. Orders arrive from Supabase when there is a connection and wait here
 * until the USSD run finishes; the result is pushed back whenever the phone is online again.
 */
class Store(ctx: Context) : SQLiteOpenHelper(ctx, "worker.db", null, 1) {

    data class Row(val ref: String, val bundle: String, val msisdn: String, val ussd: String, val amount: Int)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "create table orders (" +
                "ref text primary key, bundle text, msisdn text, ussd text, " +
                "amount integer, status text, note text, at integer)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {}

    fun upsert(ref: String, bundle: String, msisdn: String, ussd: String, amount: Int, status: String) {
        val v = ContentValues()
        v.put("ref", ref)
        v.put("bundle", bundle)
        v.put("msisdn", msisdn)
        v.put("ussd", ussd)
        v.put("amount", amount)
        v.put("status", status)
        v.put("at", System.currentTimeMillis())
        writableDatabase.insertWithOnConflict("orders", null, v, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun mark(ref: String, status: String, note: String) {
        val v = ContentValues()
        v.put("status", status)
        v.put("note", note)
        writableDatabase.update("orders", v, "ref = ?", arrayOf(ref))
    }

    fun pending(): List<Row> {
        val out = ArrayList<Row>()
        readableDatabase.rawQuery(
            "select ref, bundle, msisdn, ussd, amount from orders where status = 'pending' order by at asc limit 50",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Row(
                        c.getString(0) ?: "",
                        c.getString(1) ?: "",
                        c.getString(2) ?: "",
                        c.getString(3) ?: "",
                        c.getInt(4)
                    )
                )
            }
        }
        return out
    }

    fun done(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "select ref, note from orders where status in ('delivered','failed') and (note is null or note <> 'pushed') limit 50",
            null
        ).use { c ->
            while (c.moveToNext()) out.add((c.getString(0) ?: "") to (c.getString(1) ?: ""))
        }
        return out
    }

    fun counts(): String {
        var pending = 0
        var delivered = 0
        var failed = 0
        readableDatabase.rawQuery("select status, count(*) from orders group by status", null).use { c ->
            while (c.moveToNext()) {
                when (c.getString(0)) {
                    "pending" -> pending = c.getInt(1)
                    "delivered" -> delivered = c.getInt(1)
                    "failed" -> failed = c.getInt(1)
                }
            }
        }
        return "pending $pending · delivered $delivered · failed $failed"
    }
}
