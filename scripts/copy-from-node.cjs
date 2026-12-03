const { createRequire } = require('node:module')
const path = require('node:path')

const nodeBackend = path.resolve(__dirname, '../../knowledge-base-backend')
const { Client } = createRequire(path.join(nodeBackend, 'package.json'))('pg')

const sourceUrl = process.env.SOURCE_DATABASE_URL
if (!sourceUrl) throw new Error('SOURCE_DATABASE_URL is required')
const targetUrl = new URL(sourceUrl)
targetUrl.pathname = '/knowledge_base_java'

const source = new Client({ connectionString: sourceUrl })
const target = new Client({ connectionString: targetUrl.toString() })
const tables = ['organizations', 'users', 'sessions', 'knowledge_units', 'knowledge_state', 'document_files', 'knowledge_enum_options']

async function copyTable(table) {
  const { rows } = await source.query(`SELECT * FROM ${table}`)
  for (const row of rows) {
    const columns = Object.keys(row)
    const values = columns.map(column => row[column])
    const names = columns.map(column => `"${column}"`).join(', ')
    const placeholders = columns.map((_, index) => `$${index + 1}`).join(', ')
    const override = table === 'users' ? 'OVERRIDING SYSTEM VALUE' : ''
    const conflict = table === 'organizations' || table === 'knowledge_enum_options'
      ? `ON CONFLICT (${table === 'organizations' ? 'code' : 'category, code'}) DO UPDATE SET ${columns
          .filter(column => !['code', 'category'].includes(column))
          .map(column => `"${column}" = EXCLUDED."${column}"`).join(', ')}`
      : ''
    await target.query(`INSERT INTO ${table} (${names}) ${override} VALUES (${placeholders}) ${conflict}`, values)
  }
  console.log(`${table}: ${rows.length}`)
}

;(async () => {
  await source.connect()
  await target.connect()
  try {
    await source.query('BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY')
    await target.query('BEGIN')
    const sourceName = await source.query('SELECT current_database() AS name')
    const targetName = await target.query('SELECT current_database() AS name')
    if (sourceName.rows[0].name !== 'knowledge_base' || targetName.rows[0].name !== 'knowledge_base_java') {
      throw new Error('Unexpected source or target database')
    }
    for (const table of ['users', 'sessions', 'knowledge_units', 'knowledge_state', 'document_files']) {
      const result = await target.query(`SELECT count(*)::int AS count FROM ${table}`)
      if (result.rows[0].count !== 0) throw new Error(`Target ${table} is not empty; refusing to copy`)
    }
    for (const table of tables) await copyTable(table)
    await target.query("SELECT setval(pg_get_serial_sequence('users', 'id'), (SELECT max(id) FROM users))")
    await target.query('COMMIT')
    await source.query('COMMIT')
    console.log('COPY_COMPLETE')
  } catch (error) {
    await target.query('ROLLBACK').catch(() => {})
    await source.query('ROLLBACK').catch(() => {})
    throw error
  } finally {
    await source.end()
    await target.end()
  }
})().catch(error => {
  console.error(error.message)
  process.exitCode = 1
})
