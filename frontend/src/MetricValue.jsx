import { useEffect, useState } from 'react'

export default function MetricValue({ value }) {
  const [progress, setProgress] = useState(1)
  useEffect(() => {
    if (typeof value !== 'number' || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
    const start = performance.now()
    let frame
    function tick(time) {
      const fraction = Math.min(1, (time - start) / 350)
      setProgress(fraction)
      if (fraction < 1) frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [value])
  if (typeof value !== 'number') return value
  const formatted = number => number.toLocaleString(undefined, { maximumFractionDigits: 3 })
  return <><span aria-hidden="true">{formatted(value * progress)}</span><span className="sr-only">{formatted(value)}</span></>
}
