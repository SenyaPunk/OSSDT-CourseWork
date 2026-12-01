# SPDX-License-Identifier: Apache-2.0
"""Run dependencyInventory Gradle task first; retains upstream archive notices."""
from pathlib import Path
import io
import json
import re
import urllib.request
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
POLICY = json.loads((ROOT / 'tests/approved-runtime-licenses.json').read_text(encoding='utf-8'))
NODE_VERSION = (ROOT / 'server/.node-version').read_text(encoding='utf-8').strip()
NOTICES = ROOT / 'THIRD_PARTY_NOTICES.md'
SOURCES_SECTION = '## Данные Public Suffix List внутри OkHttp'
_, marker, source_notes = NOTICES.read_text(encoding='utf-8').partition(SOURCES_SECTION)
if not marker:
    raise ValueError(f'Missing source notices section: {SOURCES_SECTION}')
source_notes = re.sub(
    r'(?m)^Node\.js \d+\.\d+\.\d+(?= — MIT)(.*?docs/licenses/Node-)\d+\.\d+\.\d+(?=-LICENSE\.txt)',
    rf'Node.js {NODE_VERSION}\g<1>{NODE_VERSION}',
    source_notes,
    count=1,
)
OUT = ROOT / 'app/src/main/assets/licenses'
OUT.mkdir(parents=True, exist_ok=True)

def download(url, path):
    request = urllib.request.Request(url, headers={'User-Agent': 'DevSync-coursework-license-audit'})
    data = urllib.request.urlopen(request, timeout=30).read()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)

download('https://www.apache.org/licenses/LICENSE-2.0.txt', ROOT / 'LICENSE')
(OUT / 'Apache-2.0.txt').write_bytes((ROOT / 'LICENSE').read_bytes())
rows = []
for a in json.loads((ROOT / 'build/dependency-inventory.json').read_text()):
    coordinate = ':'.join(a[k] for k in ('group','artifact','version'))
    if coordinate not in POLICY:
        raise ValueError(f'Unreviewed dependency: {coordinate}. Verify its license and notices before updating the exact-version policy.')
    approved = POLICY[coordinate]
    source = approved['source']
    notice_files = []
    def extract(z, prefix=''):
        for name in z.namelist():
            upper = name.upper()
            base = upper.rsplit('/', 1)[-1]
            if any(s in base for s in ('LICENSE', 'NOTICE', 'COPYRIGHT')) and not name.endswith('/'):
                target = OUT / coordinate.replace(':', '_') / (prefix + name.replace('/', '_'))
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(z.read(name))
                notice_files.append(str(target.relative_to(OUT)).replace('\\','/'))
            if name == 'classes.jar':
                extract(ZipFile(io.BytesIO(z.read(name))), 'classes_')
    with ZipFile(a['file']) as archive:
        extract(archive)
    repository = 'https://dl.google.com/dl/android/maven2/' if a['group'].startswith('androidx.') else 'https://repo.maven.apache.org/maven2/'
    pom = repository + '/'.join((a['group'].replace('.','/'),a['artifact'],a['version'],a['artifact']+'-'+a['version']+'.pom'))
    rows.append({'coordinate':coordinate, 'license':approved['license'], 'source':source, 'pom':pom, 'notices':notice_files, 'bundledComponents':approved.get('bundledComponents', [])})
# Gradle variants may resolve more than one archive for one coordinate: retain all notices.
merged = {}
for row in rows:
    previous = merged.get(row['coordinate'])
    if previous:
        row['notices'] = sorted(set(previous['notices'] + row['notices']))
    merged[row['coordinate']] = row
rows = list(merged.values())
(OUT / 'inventory.json').write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding='utf-8')
lines = ['# Уведомления сторонних компонентов', '',
 'Общий реестр зависимостей времени выполнения сборок Android, включая инструментальную сборку fixture. Точные версии получены Gradle с учётом транзитивных зависимостей. Compose UI Test Manifest используется только в fixture. Локальные пути в реестр не включены.', '',
 'Собственный код: Copyright 2026 Арсений Кубинский, Apache-2.0. Сторонние библиотеки не изменялись. Сохранять LICENSE, copyright и NOTICE при распространении; изменения сторонних файлов отмечать отдельно. Извлечённые notices и полный Apache-2.0 включены в assets/licenses APK.', '',
 'AndroidX/Compose: Copyright The Android Open Source Project / AndroidX authors; Kotlin: JetBrains s.r.o. and contributors; Coroutines: JetBrains s.r.o. and Kotlin Programming Language contributors; Retrofit/OkHttp/Okio: Square, Inc. and contributors; Gson: Google Inc.; Guava: Google Inc.; Java annotations: JetBrains s.r.o. Точные уведомления, годы и имена сохраняются в исходных notices, а не заменяются этим перечнем.', '',
 '| Зависимость | Лицензия | Исходный код | Метаданные версии |', '|---|---|---|---|']
for r in rows:
    lines.append(f"| `{r['coordinate']}` | {r['license']} | [репозиторий]({r['source']}) | [POM]({r['pom']}) |")
NOTICES.write_text('\n'.join(lines) + '\n\n' + marker + source_notes, encoding='utf-8')
for url, name in [
 ('https://www.mozilla.org/media/MPL/2.0/index.txt', 'MPL-2.0.txt'),
 (f'https://raw.githubusercontent.com/nodejs/node/v{NODE_VERSION}/LICENSE', f'Node-{NODE_VERSION}-LICENSE.txt'),
 ('https://raw.githubusercontent.com/junit-team/junit4/r4.13.2/LICENSE-junit.txt', 'JUnit-4.13.2-LICENSE.txt'),
 ('https://raw.githubusercontent.com/hamcrest/JavaHamcrest/hamcrest-java-1.3/LICENSE.txt', 'Hamcrest-1.3-LICENSE.txt'),
 ('https://raw.githubusercontent.com/androidx/androidx/androidx-main/LICENSE.txt', 'AndroidX-LICENSE.txt'),
 ('https://raw.githubusercontent.com/JetBrains/kotlin/v2.0.21/license/LICENSE.txt', 'Kotlin-2.0.21-LICENSE.txt'),
 ('https://raw.githubusercontent.com/Kotlin/kotlinx.coroutines/1.7.3/LICENSE.txt', 'Coroutines-1.7.3-LICENSE.txt'),
 ('https://raw.githubusercontent.com/google/gson/gson-parent-2.8.5/LICENSE', 'Gson-2.8.5-LICENSE.txt'),
]:
    download(url, ROOT / 'docs/licenses' / name)
print(f'Recorded {len(rows)} runtime components; notices included in APK assets')

(OUT / 'MPL-2.0.txt').write_bytes((ROOT / 'docs/licenses/MPL-2.0.txt').read_bytes())
