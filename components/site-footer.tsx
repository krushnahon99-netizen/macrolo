import { REPO_URL } from '@/components/site-header'
import type { Release } from '@/lib/release'

export function SiteFooter({ release }: { release: Release }) {
  return (
    <footer className="flex flex-col gap-2 border-t pt-6 text-sm text-muted-foreground md:flex-row md:items-center md:justify-between">
      <p className="font-mono text-xs">
        Replay {release.versionName} (build {release.versionCode}), built from main by GitHub Actions
      </p>
      <a
        href={REPO_URL}
        target="_blank"
        rel="noreferrer"
        className="w-fit rounded-lg font-medium transition-colors hover:text-foreground"
      >
        View source on GitHub
        <span className="sr-only"> (opens in a new tab)</span>
      </a>
    </footer>
  )
}
