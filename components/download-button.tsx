'use client'

import type { MouseEvent } from 'react'
import { Download } from 'lucide-react'

type DownloadButtonProps = {
  href: string
  fileName: string
}

export function DownloadButton({ href, fileName }: DownloadButtonProps) {
  function handleClick(event: MouseEvent<HTMLAnchorElement>) {
    if (window.self === window.top) return

    // Sandboxed iframes (like the v0 preview) silently block downloads, so hand
    // the file to a new top-level tab where the browser is allowed to save it.
    event.preventDefault()
    window.open(new URL(href, window.location.href).toString(), '_blank', 'noopener')
  }

  return (
    <a
      href={href}
      download={fileName}
      onClick={handleClick}
      className="flex h-14 items-center justify-center gap-3 rounded-full bg-primary px-8 text-base font-semibold text-primary-foreground shadow-lg shadow-primary/25 transition-colors hover:bg-primary/90 focus-visible:outline-none focus-visible:ring-4 focus-visible:ring-primary/30 md:self-start"
    >
      <Download className="size-5" aria-hidden="true" />
      Download APK
    </a>
  )
}
