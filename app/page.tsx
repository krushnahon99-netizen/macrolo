import { DesktopQr } from '@/components/desktop-qr'
import { DownloadPanel } from '@/components/download-panel'
import { FeatureList } from '@/components/feature-list'
import { FloatingBars } from '@/components/floating-bars'
import { GoodToKnow } from '@/components/good-to-know'
import { InstallSteps } from '@/components/install-steps'
import { SiteFooter } from '@/components/site-footer'
import { SiteHeader } from '@/components/site-header'
import { getRelease, getSiteUrl } from '@/lib/release'

export const dynamic = 'force-static'

export default function Page() {
  const release = getRelease()

  return (
    <div className="mx-auto flex min-h-dvh max-w-5xl flex-col gap-12 px-5 py-6 md:gap-20 md:px-8 md:py-10">
      <SiteHeader versionName={release.versionName} />

      <main className="flex flex-col gap-16 md:gap-24">
        <section className="flex flex-col gap-10 md:flex-row md:items-center md:gap-12">
          <div className="flex flex-col gap-8 md:flex-1">
            <div className="flex flex-col gap-4">
              <h1 className="text-4xl font-extrabold leading-tight tracking-tight text-balance md:text-6xl">
                Do it once. Replay does it again.
              </h1>
              <p className="text-base leading-relaxed text-muted-foreground text-pretty md:text-lg">
                Replay records the steps you take on your Android phone (opening apps, tapping,
                typing, scrolling) and repeats them whenever you tap Run.
              </p>
            </div>
            <DownloadPanel release={release} />
            <DesktopQr url={getSiteUrl()} />
          </div>
          <FloatingBars className="md:flex-1" />
        </section>

        <InstallSteps fileName={release.fileName} />

        <div className="flex flex-col gap-16 md:flex-row md:items-start md:gap-12">
          <div className="md:flex-1">
            <FeatureList />
          </div>
          <div className="md:flex-1">
            <GoodToKnow />
          </div>
        </div>
      </main>

      <SiteFooter release={release} />
    </div>
  )
}
