import { ArrowUpRight } from 'lucide-react'
import { AppIcon } from '@/components/app-icon'

export const REPO_URL = 'https://github.com/krushnahon99-netizen/macrolo'

export function SiteHeader({ versionName }: { versionName: string }) {
  return (
    <header className="flex items-center justify-between gap-4">
      <a href="/" className="flex items-center gap-3 rounded-lg">
        <AppIcon className="size-9" />
        <span className="flex items-baseline gap-2">
          <span className="text-lg font-bold tracking-tight">Replay</span>
          <span className="font-mono text-xs text-muted-foreground">v{versionName}</span>
        </span>
      </a>
      <a
        href={REPO_URL}
        target="_blank"
        rel="noreferrer"
        className="flex items-center gap-1 rounded-lg text-sm font-medium text-muted-foreground transition-colors hover:text-foreground"
      >
        Source
        <ArrowUpRight className="size-4" aria-hidden="true" />
        <span className="sr-only">(opens GitHub in a new tab)</span>
      </a>
    </header>
  )
}
