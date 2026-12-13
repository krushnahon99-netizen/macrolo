import QRCode from 'qrcode'

export async function DesktopQr({ url }: { url: string }) {
  const svg = await QRCode.toString(url, {
    type: 'svg',
    margin: 0,
    errorCorrectionLevel: 'M',
    color: { dark: '#15171c', light: '#0000' },
  })

  return (
    <div className="hidden items-center gap-5 rounded-3xl bg-card p-4 md:flex md:self-start">
      <div
        role="img"
        aria-label={`QR code linking to ${url}`}
        className="size-24 shrink-0 [&_svg]:size-full"
        dangerouslySetInnerHTML={{ __html: svg }}
      />
      <p className="max-w-52 text-sm leading-relaxed text-muted-foreground text-pretty">
        On a computer? Scan this with your phone&apos;s camera to open this page there.
      </p>
    </div>
  )
}
