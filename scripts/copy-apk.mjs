import { copyFileSync, mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const source = fileURLToPath(new URL('../android/release/Replay.apk', import.meta.url))
const targetDir = fileURLToPath(new URL('../public/downloads/', import.meta.url))

mkdirSync(targetDir, { recursive: true })
copyFileSync(source, `${targetDir}Replay.apk`)
console.log('Copied android/release/Replay.apk to public/downloads/Replay.apk')
