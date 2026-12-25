import React from 'react';

const cloudSuiteHighlights: string[] = [
  "Save unsaved WhatsApp chats & raw +234 / +1 numbers with real profile names",
  "Replace generic nicknames ('Customer 2', 'IG Tailor', 'Dispatch') with official WhatsApp names",
  "Enrich contacts with verified WhatsApp Business company, category, email, website & address",
  "Auto-create searchable Google & Device Contact Groups (e.g. 'WhatsApp • Logistics')",
  "Opt-in cleanup for secondary phone numbers not registered on WhatsApp (keep landlines & active SIMs)",
  "Preview-first confirmation, .vcf / .csv exports & 1-tap Undo for Trash, Name Upgrades, Secondary Number Pruning & Duplicate Linking"
];

export const WhatsAppSection: React.FC = () => {
  return (
    <section id="whatsapp" className="py-24 relative overflow-hidden scroll-mt-32" aria-labelledby="whatsapp-heading">
      {/* Background Gradient */}
      <div className="absolute inset-0 bg-gradient-to-b from-[#0B120E] to-dark z-0"></div>

      <div className="container mx-auto px-6 relative z-10">
        <div className="glass-panel rounded-3xl p-8 md:p-16 border border-brand/20 bg-gradient-to-br from-[#0a1a10] to-[#050505]">
          <div className="flex flex-col lg:flex-row items-center gap-12">

            <div className="flex-1 space-y-8">
              <div className="inline-block px-4 py-1 rounded-full bg-brand/10 text-brand text-xs font-bold uppercase tracking-widest">
                WhatsApp Cloud Suite
              </div>
              <h2 id="whatsapp-heading" className="text-3xl md:text-5xl font-bold">
                WhatsApp <span className="text-brand">Cloud Suite</span> &amp; Intelligence
              </h2>
              <p className="text-gray-400 text-lg">
                Connect WhatsApp Cloud when you want to recover contact names, enrich verified business profiles, organize searchable industry labels, and review secondary numbers not registered on WhatsApp — with preview-first confirmation and 1-tap Undo for destructive and rename actions.
              </p>

              <ul className="space-y-4 list-none p-0 m-0">
                {cloudSuiteHighlights.map((item) => (
                  <li key={item} className="flex items-start gap-3">
                    <div className="w-6 h-6 mt-0.5 rounded-full bg-brand/20 flex items-center justify-center text-brand shrink-0">
                      <svg className="w-3.5 h-3.5" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={3} d="M5 13l4 4L19 7" /></svg>
                    </div>
                    <span className="text-gray-300 font-medium">{item}</span>
                  </li>
                ))}
              </ul>
            </div>

            <div className="flex-1 w-full max-w-md space-y-4">
              <div className="relative bg-black/50 p-6 rounded-2xl border border-white/10 backdrop-blur-xl">
                <div className="flex items-center justify-between mb-5">
                  <span className="text-gray-400 text-xs font-semibold uppercase tracking-wider">WhatsApp Detection</span>
                  <span className="text-brand text-xs bg-brand/10 px-2.5 py-1 rounded-full font-semibold">Cloud Linked</span>
                </div>

                <ul className="space-y-2.5 list-none p-0 m-0">
                  <li className="flex items-center justify-between p-3 rounded-lg bg-white/5 border border-white/5">
                    <div className="flex items-center gap-3">
                      <div className="w-8 h-8 rounded-full bg-green-900/50 flex items-center justify-center text-brand text-xs font-bold" aria-hidden="true">WA</div>
                      <span className="text-sm">WhatsApp Personal</span>
                    </div>
                    <span className="font-mono text-brand font-semibold">1,053</span>
                  </li>
                  <li className="flex items-center justify-between p-3 rounded-lg bg-white/5 border border-white/5">
                    <div className="flex items-center gap-3">
                      <div className="w-8 h-8 rounded-full bg-blue-900/50 flex items-center justify-center text-blue-400 text-xs font-bold" aria-hidden="true">WB</div>
                      <span className="text-sm">WhatsApp Business</span>
                    </div>
                    <span className="font-mono text-blue-400 font-semibold">588</span>
                  </li>
                  <li className="flex items-center justify-between p-3 rounded-lg bg-white/5 border border-white/5 opacity-70">
                    <div className="flex items-center gap-3">
                      <div className="w-8 h-8 rounded-full bg-gray-700 flex items-center justify-center text-gray-300 text-xs font-bold" aria-hidden="true">NA</div>
                      <span className="text-sm">Non-WhatsApp (Trashable)</span>
                    </div>
                    <span className="font-mono text-gray-300">8,678</span>
                  </li>
                </ul>
              </div>

              <div className="relative bg-black/50 p-6 rounded-2xl border border-brand/20 backdrop-blur-xl">
                <div className="flex items-center justify-between mb-4">
                  <span className="text-brand text-xs font-bold uppercase tracking-wider">Cloud Suite Actions Ready</span>
                  <span className="text-gray-400 text-xs">Preview + Undo</span>
                </div>
                <ul className="space-y-2.5 text-xs list-none p-0 m-0">
                  <li className="p-2.5 rounded-lg bg-white/5 border border-white/5 flex items-center justify-between gap-2">
                    <span className="text-gray-300">Nickname Upgrade: <strong className="text-white">Customer 2 → Amina Bello</strong></span>
                    <span className="text-brand font-semibold shrink-0">1-Tap Undo</span>
                  </li>
                  <li className="p-2.5 rounded-lg bg-white/5 border border-white/5 flex items-center justify-between gap-2">
                    <span className="text-gray-300">Biz Profile: <strong className="text-white">+ Company, Email &amp; Website</strong></span>
                    <span className="text-blue-400 font-semibold shrink-0">Preview</span>
                  </li>
                  <li className="p-2.5 rounded-lg bg-white/5 border border-white/5 flex items-center justify-between gap-2">
                    <span className="text-gray-300">Smart Group: <strong className="text-white">WhatsApp • Logistics</strong></span>
                    <span className="text-blue-400 font-semibold shrink-0">Preview</span>
                  </li>
                  <li className="p-2.5 rounded-lg bg-white/5 border border-white/5 flex items-center justify-between gap-2">
                    <span className="text-gray-300">Multi-Number Card: <strong className="text-white">Review non-WhatsApp secondary line</strong></span>
                    <span className="text-amber-400 font-semibold shrink-0">Opt-In + Undo</span>
                  </li>
                </ul>
              </div>
            </div>

          </div>
        </div>
      </div>
    </section>
  );
};
