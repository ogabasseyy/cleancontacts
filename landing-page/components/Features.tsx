import React from 'react';

interface FeatureItem {
  badge: string;
  title: string;
  desc: string;
  icon: React.ReactNode;
}

const features: FeatureItem[] = [
  {
    badge: "On-Device",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" /></svg>
    ),
    title: "12-Type Junk Detection",
    desc: "Instantly spots missing names, missing numbers, emoji-only entries, repetitive digits, fancy Unicode fonts, and invalid characters."
  },
  {
    badge: "On-Device",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M8 7h12m0 0l-4-4m4 4l-4 4m0 6H4m0 0l4 4m-4-4l4-4" /></svg>
    ),
    title: "Cross-Account Merge",
    desc: "Finds exact and fuzzy 82%-similarity duplicates across Google, iCloud, and device storage and consolidates them cleanly."
  },
  {
    badge: "Cloud Suite",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M18 9v3m0 0v3m0-3h3m-3 0h-3m-2-5a4 4 0 11-8 0 4 4 0 018 0zM3 20a6 6 0 0112 0v1H3v-1z" /></svg>
    ),
    title: "Save Unsaved WhatsApp Chats",
    desc: "Recover real WhatsApp profile and verified business names for unsaved chat threads and raw +234 / +1 phone-number-only contacts."
  },
  {
    badge: "New • Cloud Suite",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M11 5H6a2 2 0 00-2 2v11a2 2 0 002 2h11a2 2 0 002-2v-5m-1.414-9.414a2 2 0 112.828 2.828L11.828 15H9v-2.828l8.586-8.586z" /></svg>
    ),
    title: "Upgrade Placeholder Nicknames",
    desc: "Review side-by-side diffs to replace generic names like 'Customer 2', 'IG Tailor', or 'Dispatch' with official WhatsApp names."
  },
  {
    badge: "New • Cloud Suite",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M19 21V5a2 2 0 00-2-2H7a2 2 0 00-2 2v16m14 0h2m-2 0h-5m-9 0H3m2 0h5M9 7h1m-1 4h1m4-4h1m-1 4h1m-5 10v-5a1 1 0 011-1h2a1 1 0 011 1v5m-4 0h4" /></svg>
    ),
    title: "Business Profile Enrichment",
    desc: "Auto-fill missing Company, Category, Business Email, Website URLs, Street Address, and Business Description (Bio on Android) without overwriting your existing data."
  },
  {
    badge: "New • Cloud Suite",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M7 7h.01M7 3h5c.512 0 1.024.195 1.414.586l7 7a2 2 0 010 2.828l-7 7a2 2 0 01-2.828 0l-7-7A1.994 1.994 0 013 12V7a4 4 0 014-4z" /></svg>
    ),
    title: "Smart Business Category Labels",
    desc: "Automatically organizes merchants into searchable Google and Device Contact Groups such as 'WhatsApp • Retail' or 'WhatsApp • Logistics'."
  },
  {
    badge: "New • Cloud Suite",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M3 5a2 2 0 012-2h3.28a1 1 0 01.948.684l1.498 4.493a1 1 0 01-.502 1.21l-2.257 1.13a11.042 11.042 0 005.516 5.516l1.13-2.257a1 1 0 011.21-.502l4.493 1.498a1 1 0 01.684.949V19a2 2 0 01-2 2h-1C9.716 21 3 14.284 3 6V5z" /></svg>
    ),
    title: "Dead Secondary Number & E.164 Fixer",
    desc: "Standardizes local numbers to international +E.164 format and prunes dead secondary lines on multi-number contacts while keeping active WhatsApp numbers."
  },
  {
    badge: "Privacy Shield",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z" /></svg>
    ),
    title: "Sensitive Data & Safe List Shield",
    desc: "Detects SSNs, BVNs, PINs, shortcodes, and email-only contacts on-device and shields them from automated non-WhatsApp or junk purges."
  },
  {
    badge: "Reversible",
    icon: (
      <svg className="w-6 h-6" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M4 16v1a3 3 0 003 3h10a3 3 0 003-3v-1m-4-4l-4 4m0 0l-4-4m4 4V4" /></svg>
    ),
    title: "Reversible Trash, 1-Tap Undo & VCF/CSV",
    desc: "Every deletion stages in Trash first, every rename or number prune has a 1-tap Undo snapshot, and clean lists export directly to .vcf or .csv."
  }
];

export const Features: React.FC = () => {
  return (
    <section id="features" className="py-20 bg-dark relative scroll-mt-32" aria-labelledby="features-heading">
      <div className="container mx-auto px-6">
        <div className="mb-16 text-center max-w-2xl mx-auto">
          <div className="inline-block px-4 py-1 mb-4 rounded-full bg-brand/10 text-brand text-xs font-bold uppercase tracking-widest">
            Complete Features Directory
          </div>
          <h2 id="features-heading" className="text-3xl md:text-5xl font-bold mb-6">Powerful Cleaning &amp; Enrichment Tools</h2>
          <p className="text-gray-400">From 100% on-device duplicate &amp; junk removal across 50,000+ contacts to cloud-unlocked WhatsApp name recovery and business enrichment.</p>
        </div>

        <ul className="grid md:grid-cols-2 lg:grid-cols-3 gap-6 list-none p-0 m-0">
          {features.map((f) => (
            <li key={f.title} className="glass-panel p-8 rounded-2xl hover:bg-white/10 hover:-translate-y-1 transition-all duration-300 group">
              <div className="flex items-center justify-between mb-6">
                <div className="w-12 h-12 bg-gray-800 rounded-xl flex items-center justify-center text-white group-hover:scale-110 group-hover:bg-brand group-hover:text-black transition-all duration-300">
                  {f.icon}
                </div>
                <span className="text-xs font-semibold px-2.5 py-1 rounded-full bg-white/5 text-brand border border-brand/20">
                  {f.badge}
                </span>
              </div>
              <h3 className="text-xl font-bold mb-3">{f.title}</h3>
              <p className="text-gray-400 text-sm leading-relaxed">{f.desc}</p>
            </li>
          ))}
        </ul>
      </div>
    </section>
  );
};
