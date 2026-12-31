# Indexing

`zpa-atlas index` reads a folder of sources and writes one index file, a SQLite database.

```sh
zpa-atlas index --sources path/to/sources --out atlas.db --compilation-schema HR
zpa-atlas index --project hr.yaml
zpa-atlas stats atlas.db
```

| Option | What it does |
|---|---|
| `--sources`, `--out` | The folder to read, and the index file to write. |
| `--compilation-schema` | The schema of the code that does not name its owner. Without it (and without a `--schema-paths` match), keys show `~` for that schema. |
| `--schema-paths` | When the code of several schemas sits in one folder: `pattern=SCHEMA,…`, globs relative to `--sources` with `/` separators (`**` any folders, `*` any characters but `/`). The first pattern that matches a file gives the schema of its code that does not name its owner; other files keep `--compilation-schema`. The same syntax as zpa-cli `--schema-paths` and `sonar.zpa.schemaPaths`. Example: `billing/**=BILLING,shop/**=SHOP`. |
| `--extensions` | The files to read. Default: `sql,pkg,pks,pkb,fun,pcd,tgg,prc,tpb,trg,typ,tab,tps`. Forms modules (`_fmb.xml`) are read whatever it says: see [Oracle Forms modules](forms.md). |
| `--encoding` | `auto` (default: each file read as UTF-8, else windows-1252), or one charset for every file. |
| `--database-version`, `--ccflags` | The values conditional compilation (`$IF`) sees, as on the database. The version defaults to the one of `--oracle-url`. |
| `--nls-length-semantics` | `BYTE` (default) or `CHAR`: how a length written without a unit (`varchar2(10)`) counts, as your code is compiled. With `--oracle-…`, the dictionary tells it for each unit. |
| `--oracle-…` | Read the Oracle dictionary: see [Using the Oracle dictionary](#using-the-oracle-dictionary). |
| `--project` | Take the options from a project file: see [Project files](#project-files). |
| `--incremental` | Walk only the files a change can affect: see [Incremental indexing](#incremental-indexing). |
| `--oracle-offline` | Away from the database, use the dictionary an earlier `--incremental` run kept, without connecting or checking that the database did not change; give the Oracle options it was kept with, no password. The run stops, saying why, when the kept dictionary cannot answer it. |
| `--threads` | How many files to read at once. Default: the number of processors. |
| `--phase-times` | Print how long each phase took, and the slowest files. |

- Each run writes a new file and renames it over the old one at the end, so a server can keep serving while you index.
- `stats` prints a summary of an index.
- Exit codes: 0 success, 2 invalid usage, 3 execution failure.
- In a container: see [Running in a container](container.md).

## Using the Oracle dictionary

From the sources alone, uses the code cannot confirm stay `UNVERIFIED`. With the dictionary, Atlas confirms them and
learns what only the database knows: each table's columns and their types, the keys, the synonyms. See
[The Oracle dictionary](concepts.md#the-oracle-dictionary).

1. **Driver:** download the Oracle JDBC driver JAR (e.g. `ojdbc17.jar`) from
   [Oracle's JDBC downloads page](https://www.oracle.com/database/technologies/appdev/jdbc-downloads.html) and put it
   in the `drivers` folder of the distribution, `atlas-cli/build/install/zpa-atlas/drivers/`.
2. **Password:** put it in the environment variable `ZPA_ORACLE_PASSWORD`, or name another with
   `--oracle-password-env`. It is never an option.
3. **Schemas:** `--oracle-schemas` reads whole schemas; `--oracle-relations OWNER.TABLE` reads single tables or views.
4. **User:** a user with `SELECT ANY TABLE` gives complete lists of the foreign keys that reference each table.

```sh
export ZPA_ORACLE_PASSWORD=...
zpa-atlas index --sources path/to/sources --out atlas.db --compilation-schema HR \
  --oracle-url jdbc:oracle:thin:@//host:1521/SERVICE --oracle-user HR --oracle-schemas HR
```

## Project files

A project file keeps a codebase's options in one place, so you index it with `zpa-atlas index --project hr.yaml`:

```yaml
# the project "hr": hr.yaml
sources: ../src/hr              # required
index: ../data/hr.db            # required: the index file to write
extensions: [sql, pks, pkb]
encoding: auto
compilationSchema: HR
schemaPaths: "billing/**=BILLING,shop/**=SHOP"
databaseVersion: "19"
ccflags: "debug:TRUE, level:2"
nlsLengthSemantics: BYTE
oracle:                         # optional
  url: jdbc:oracle:thin:@//db.example.com:1521/orcl
  user: atlas_reader
  passwordEnv: HR_DB_PASSWORD   # the password itself never goes in the file
  schemas: [hr, common]
  relations: [other.some_table]
tabWidth: 2                     # optional: how wide the page shows a tab, 2, 4 or 8
```

- **The project's name** is the file's name without `.yaml`.
- **Each key is an option** of `index`, in camel case: `compilationSchema` is `--compilation-schema`, and `index` is
  `--out`. `tabWidth` is for `serve`.
- **Paths** are relative to the file's folder.
- **An option on the command line wins** over the file: `--out other.db` writes elsewhere.
- **A project file is configuration, like a build script**: it chooses where `index` reads and writes and which
  database it connects to, with the password of which variable. `index` prints that host and that variable before it
  connects. Index only with project files you trust.

`serve --projects` serves a folder of project files: see [Serving several projects](serving.md#serving-several-projects).

## Incremental indexing

`index --incremental` keeps a cache beside the index (`<index file>.facts`) and, on the next run, reads again only the
files that changed and those a change can affect, such as the callers of a procedure whose signature changed. It also
keeps the text index of the sources (`<index file>.text`, with its `.text.manifest`), which the next run updates with
the files that changed. The index it writes answers as a full run's, in the same order: only the ids of the rows, and the
`nextAfter` that names one, may differ. A file that did not change keeps the ids of its rows, and an entity its id, from
the index the run replaces; now and then, where many files were added in one place, a few files around them get new ones.

The run updates a copy of the index, writing only what differs, and the copy then replaces it: a run that is stopped
leaves the index as it was, and a server open on it keeps answering. There must be room beside the index for the copy.
When much of the index changes, or the one there was not written by an incremental run of the same format, the index is
written whole instead; `--phase-times` says which. To have it written whole, delete the index file.

The cache keeps each file apart: a run reads from it only the files whose rows it has to make again, and writes only
those that changed. Of two runs of one index at the same time, only the last to end updates it. A run stopped while it
updates the cache may leave a `<index file>.facts-journal`, from which the next run puts the cache back as it was: move
or delete the two files together. A cache found damaged is written again by a full run, which says so.

A run that reads no file again, with no file added or removed, leaves the cache as it was: its line ends with
`the facts cache is kept as it was`.

When nothing changed at all, the run ends before it reads the sources and leaves every file as it was: its line starts
with `Incremental run: the index is kept as it was`. The run that wrote the index recorded beside it
(`<index file>.kept`) what it was written from: the options, the builds of Atlas, ZPA and the readers, and every source
with its checksum. The next run compares itself with that record. With the Oracle options, the check of the database
described below must also find nothing changed; with `--oracle-offline`, the kept dictionary must be the same. If the
index or a file kept with it was replaced, changed or deleted, or something cannot be compared, the run goes on as usual
and its `[unchanged]` line says why.

A run reads everything again when the options, the dictionary or the build of ZPA changed, or when what the cache keeps
is written differently by this version of Atlas. A new build of Atlas that reads the sources the same way reuses the
cache. A Forms module is read again when the JAR of its [reader](forms.md#serving) changed, even if its file did not.

With the Oracle options, it also keeps what the dictionary load read (`<index file>.dictionary`, without the password).
The next run reads the dictionary from it, instead of from the database, when the connection, the requested schemas and
relations, the compilation schema, the JDBC driver and the build of ZPA are the same, the sources ask the dictionary for
the same objects, and a quick check of the database finds that nothing the load read has changed: the objects of every
schema it read, the keys that reference them, and the privileges of the user. Otherwise the dictionary is loaded from
the database again.
