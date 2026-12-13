import { DownloadButton } from '@/components/download-button'
import type { Release } from '@/lib/release'

export function DownloadPanel({ release }: { release: Release }) {
  return (
    <div className="flex flex-col gap-3">
      <DownloadButton href={release.downloadPath} fileName={release.fileName} />
      <p className="flex flex-wrap gap-x-3 gap-y-1 font-mono text-xs text-muted-foreground md:pl-2">
        <span>v{release.versionName}</span>
        <span aria-hidden="true">/</span>
        <span>{release.sizeLabel}</span>
        <span aria-hidden="true">/</span>
        <span>Android {release.minAndroid}+</span>
      </p>
      <details className="group text-sm md:pl-2">
        <summary className="w-fit cursor-pointer text-muted-foreground transition-colors hover:text-foreground">
          SHA-256 checksum
        </summary>
        <p className="mt-2 break-all rounded-lg bg-card p-3 font-mono text-xs leading-relaxed text-foreground">
          {release.sha256}
        </p>
      </details>
    </div>
  )
}
