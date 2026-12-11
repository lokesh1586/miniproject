import config from '../../shared/finder-search.json' with { type: 'json' }

export const { countries, cargoCategories } = config
const calendar = new Intl.DateTimeFormat('en-GB', {
  timeZone: config.timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
})

export function earliestDeparture(now = new Date()) {
  const parts = Object.fromEntries(calendar.formatToParts(now).map(({ type, value }) => [type, value]))
  const date = new Date(Date.UTC(Number(parts.year), Number(parts.month) - 1, Number(parts.day) + config.leadDays))
  return date.toISOString().slice(0, 10)
}

export function requiresAdminReview(category) {
  return cargoCategories.some(option => option.label === category && option.requiresAdminReview)
}
