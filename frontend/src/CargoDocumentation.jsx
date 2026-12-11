import { useEffect, useState } from 'react'
import { downloadEvidence, evidenceBlob, uploadEvidence } from './providerListings'

export const sharingItems = {
  IDENTITY: 'Provider identity and company verified',
  CARRIER_AUTHORIZATION: 'Carrier authorization for sharing unused container space verified',
  VESSEL: 'Ship and IMO details verified', CONTAINER: 'Container ID and voyage details verified',
  SLOT: 'Carrier booking or slot confirmation document verified', CAPACITY: 'Available volume and weight capacity verified',
}
export const cargoItems = {
  DESCRIPTION: 'Cargo description verified', HS_STOCK: 'HS code and applicable stock details verified',
  INVOICE: 'Commercial invoice verified', PACKING_LIST: 'Packing list verified', PHOTOS: 'Cargo photographs reviewed',
  VIDEO: 'Cargo video reviewed', DIMENSIONS: 'Cargo dimensions and weight verified',
  COMPATIBILITY: 'Restricted goods and compatibility checked', INSPECTION: 'Required physical inspection and clearance recorded',
}

export function Checklist({ items, checks = [], disabled, onChange, inspectionRequired }) {
  const count = Object.keys(items).filter(key => checks?.includes(key)).length
  const total = Object.keys(items).length
  return <details className="review-checklist"><summary>Verification checklist · {count} of {total}</summary>
    <progress aria-label="Verification progress" value={count} max={total}/>
    {Object.entries(items).map(([key, label]) => <label className="check-row" key={key}>
      <input type="checkbox" checked={checks?.includes(key) || false}
        disabled={disabled || key === 'INSPECTION' && inspectionRequired} onChange={e => onChange(key, e.target.checked)}/>
      <span>{label}</span>{checks?.includes(key) && <strong className="verified-tick" aria-label="Verified">✓</strong>}
    </label>)}
  </details>
}

export function EvidenceFile({ id, label }) {
  const [open, setOpen] = useState(false)
  const [preview, setPreview] = useState(null)
  const [error, setError] = useState('')
  useEffect(() => {
    if (!open) return
    const controller = new AbortController()
    let url
    setError('')
    evidenceBlob(id, controller.signal).then(blob => {
      if (controller.signal.aborted) return
      url = URL.createObjectURL(blob)
      setPreview({ url, type: blob.type })
    }).catch(err => { if (!controller.signal.aborted) setError(err.message) })
    return () => { controller.abort(); if (url) URL.revokeObjectURL(url); setPreview(null) }
  }, [id, open])
  return <div className="evidence-file"><span>{label}</span>
    <div className="provider-actions"><button type="button" className="button secondary" aria-expanded={open}
      onClick={() => setOpen(!open)}>{open ? 'Close preview' : 'Preview'}</button>
      <button type="button" className="button secondary" onClick={() => downloadEvidence(id).catch(err => setError(err.message))}>Download</button></div>
    {open && preview && (preview.type.startsWith('image/') ? <img alt={label} src={preview.url}/> :
      preview.type === 'video/mp4' ? <video controls src={preview.url}/> : <div><object type="application/pdf" data={preview.url} aria-label={label}/><a href={preview.url} target="_blank" rel="noopener noreferrer">Open PDF preview</a></div>)}
    {error && <p role="alert">{error}</p>}
  </div>
}

const fields = [
  ['invoice', 'INVOICE', 'Commercial invoice'], ['packingList', 'PACKING_LIST', 'Packing list'],
  ['photos', 'CARGO_PHOTO', 'Cargo photographs'], ['video', 'VIDEO', 'Cargo verification video'],
  ['additional', 'ADDITIONAL', 'Shipment-specific documents'],
]
const multiple = key => key === 'photos' || key === 'additional'
const accept = kind => kind === 'VIDEO' ? 'video/mp4' : kind === 'CARGO_PHOTO' ? 'image/jpeg,image/png' : 'application/pdf,image/jpeg,image/png'

export function DocumentList({ docs }) {
  return <details><summary>Cargo documents and media</summary>{fields.map(([key, , label]) =>
    [docs[key]].flat().filter(Boolean).map((id, i) => <EvidenceFile key={key + id + i} id={id} label={label + (multiple(key) ? ' ' + (i + 1) : '')}/>))}</details>
}

function LocalPhoto({ file }) {
  const [url, setUrl] = useState('')
  useEffect(() => {
    const url = URL.createObjectURL(file)
    setUrl(url)
    return () => URL.revokeObjectURL(url)
  }, [file])
  return url && <img className="cargo-photo" src={url} alt={file.name}/>
}

export function DocumentationForm({ cargo, existing, additionalRequired, disabled, onSubmit, onSaveDraft }) {
  const [photos, setPhotos] = useState([])
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  async function submit(event) {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    setSaving(true)
    setError('')
    try {
      const docs = { description: data.get('description'), hsCode: data.get('hsCode'),
        stockCode: data.get('stockCode'), declared: data.has('declared') }
      for (const [key, kind] of fields) {
        const files = data.getAll(key).filter(file => file.size)
        if (files.length > 10) throw new Error('Choose up to ten files per group.')
        const refs = []
        for (const file of files) refs.push(await uploadEvidence(kind, file))
        docs[key] = refs.length ? (multiple(key) ? refs : refs[0]) : existing?.[key] ?? (multiple(key) ? [] : null)
      }
      await onSubmit(docs)
    } catch (err) { setError(err.message) } finally { setSaving(false) }
  }
  return <form onSubmit={submit} className="cargo-form"><fieldset disabled={disabled || saving}><legend>Cargo documentation</legend>
    <p>{cargo.cargoCategory} · {cargo.quantity} × {cargo.lengthCm} × {cargo.widthCm} × {cargo.heightCm} cm · {cargo.grossWeightKg} kg total</p>
    <label>Detailed cargo description<textarea required maxLength={2000} name="description" defaultValue={existing?.description}/></label>
    <label>HS code<input required name="hsCode" pattern="[0-9]{6}([0-9]{2}){0,2}" defaultValue={existing?.hsCode}/></label>
    <label>Internal stock or product code (if applicable)<input name="stockCode" maxLength={100} defaultValue={existing?.stockCode}/></label>
    <small>PDF, JPEG or PNG for documents, JPEG or PNG for photographs, and MP4 for video. Maximum 5 MB per file.</small>
    {fields.map(([key, kind, label]) => <label key={key}>{label}{existing?.[key]?.length ? ' · replace existing' : ''}
      <input type="file" name={key} multiple={multiple(key)} accept={accept(kind)}
        required={(key !== 'additional' || additionalRequired) && !existing?.[key]?.length}
        onChange={key === 'photos' ? e => setPhotos(Array.from(e.target.files)) : undefined}/></label>)}
    <div className="cargo-photos">{photos.map((photo, i) => <LocalPhoto key={i} file={photo}/>)}</div>
    <label className="check-row"><input required type="checkbox" name="declared"/>I declare that the cargo details and documents are accurate and complete.</label>
    <button className="button primary">{saving ? 'Submitting documentation…' : 'Submit for provider review'}</button>
    {onSaveDraft && <button type="button" className="button secondary" onClick={onSaveDraft}>Save with documentation pending</button>}
  </fieldset>{error && <p role="alert" className="provider-error">{error}</p>}</form>
}
