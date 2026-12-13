import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import path from 'node:path'
import { cache } from 'react'

const releaseDir = path.join(process.cwd(), 'android', 'release')

const ANDROID_VERSION_BY_SDK: Record<number, string> = {
  21: '5.0',
  22: '5.1',
  23: '6.0',
  24: '7.0',
  25: '7.1',
  26: '8.0',
  27: '8.1',
  28: '9',
  29: '10',
  30: '11',
  31: '12',
  32: '12L',
  33: '13',
  34: '14',
  35: '15',
  36: '16',
}

type VersionFile = {
  versionName: string
  versionCode: number
  minSdk: number
}

export type Release = {
  versionName: string
  versionCode: number
  minAndroid: string
  sizeLabel: string
  sha256: string
  fileName: string
  downloadPath: string
}

export const DOWNLOAD_PATH = '/downloads/Replay.apk'

export const getRelease = cache((): Release => {
  const version = JSON.parse(
    readFileSync(path.join(releaseDir, 'version.json'), 'utf8'),
  ) as VersionFile
  const apk = readFileSync(path.join(releaseDir, 'Replay.apk'))

  return {
    versionName: version.versionName,
    versionCode: version.versionCode,
    minAndroid: ANDROID_VERSION_BY_SDK[version.minSdk] ?? `API ${version.minSdk}`,
    sizeLabel: `${(apk.byteLength / 1_000_000).toFixed(1)} MB`,
    sha256: createHash('sha256').update(apk).digest('hex'),
    fileName: `Replay-${version.versionName}.apk`,
    downloadPath: DOWNLOAD_PATH,
  }
})

export function getSiteUrl() {
  const host = process.env.VERCEL_PROJECT_PRODUCTION_URL
  return host ? `https://${host}` : 'http://localhost:3000'
}
