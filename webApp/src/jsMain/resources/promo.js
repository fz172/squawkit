// @ts-check
/**
 * The promo & vertical pages' shared script. Deliberately small enough to type-check with
 * `// @ts-check` and jsconfig.json rather than a build step — if it outgrows that, see the design
 * doc's §6.1 for the esbuild escape hatch.
 *
 * Nothing here is required to read the page: it is a static document, and every section renders
 * without JavaScript.
 */
(function () {
  'use strict';

  // --- returning visitors -------------------------------------------------
  // Someone who has signed in on this device before has already read the pitch. Send them to the
  // login page before anything else runs — this fires in milliseconds, where the same redirect
  // inside the app would cost a multi-megabyte bundle download first.
  //
  // Only the promo homepage skips ahead. The vertical pages (/aircraft, /car, ...) share this
  // script but are landing pages someone chose to open directly.
  const isPromoPage = location.pathname === '/' || location.pathname === '/index.html';
  try {
    if (isPromoPage && localStorage.getItem('squawkit.hasSignedIn') === '1') {
      location.replace('/login');
      return;
    }
  } catch (e) {
    // Private mode, or storage blocked entirely. Show the page.
  }

  // --- mobile nav ---------------------------------------------------------
  const toggle = document.getElementById('nav-toggle');
  const nav = document.getElementById('site-nav');

  if (toggle && nav) {
    const setOpen = function (/** @type {boolean} */ open) {
      nav.setAttribute('data-open', String(open));
      toggle.setAttribute('aria-expanded', String(open));
      toggle.setAttribute('aria-label', open ? 'Close menu' : 'Open menu');
    };

    toggle.addEventListener('click', function () {
      setOpen(nav.getAttribute('data-open') !== 'true');
    });

    // Tapping a section link should close the sheet, not leave it covering the target.
    nav.addEventListener('click', function (event) {
      if (event.target instanceof Element && event.target.closest('a')) setOpen(false);
    });

    document.addEventListener('keydown', function (event) {
      if (event.key === 'Escape' && nav.getAttribute('data-open') === 'true') {
        setOpen(false);
        toggle.focus();
      }
    });

    // The sheet is a mobile-only affordance; leaving it open across the breakpoint strands it.
    const wide = window.matchMedia('(min-width: 781px)');
    wide.addEventListener('change', function (event) {
      if (event.matches) setOpen(false);
    });
  }

  // --- sticky header elevation --------------------------------------------
  const header = document.getElementById('site-header');
  if (header) {
    const syncHeader = function () {
      header.classList.toggle('is-scrolled', window.scrollY > 24);
    };
    syncHeader();
    window.addEventListener('scroll', syncHeader, { passive: true });
  }

  // --- scroll-linked GPU parallax (desktop + mobile) ----------------------
  // Moves oversized [data-parallax] layers via CSS custom property --py inside overflow:clip
  // containers. Uses IntersectionObserver so off-screen sections cost zero work, reduces travel
  // on narrow touch screens, and disables cleanly when prefers-reduced-motion is active.
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
  const parallaxEls = Array.from(document.querySelectorAll('[data-parallax]')).filter(
    function (el) { return el instanceof HTMLElement; }
  );

  if (parallaxEls.length > 0 && !reducedMotion.matches) {
    /** @type {Set<HTMLElement>} */
    const visible = new Set();
    let rafId = 0;

    const updateParallax = function () {
      rafId = 0;
      const vh = Math.min(window.innerHeight || 800, 1100);
      const mobileScale = window.innerWidth <= 720 ? 0.55 : 1;

      visible.forEach(function (el) {
        const host = el.parentElement;
        if (!host) return;
        const speed = parseFloat(el.getAttribute('data-parallax') || '0.25');
        const rect = host.getBoundingClientRect();
        // Normalized progress around viewport center (-1..+1)
        const progress = ((rect.top + rect.height * 0.5) - vh * 0.5) / (vh + rect.height);
        const maxShift = Math.min(rect.height * 0.22, 140) * mobileScale;
        const offset = Math.max(-maxShift, Math.min(maxShift, progress * speed * vh * 0.55 * mobileScale));
        el.style.setProperty('--py', offset.toFixed(2) + 'px');
      });
    };

    const scheduleParallax = function () {
      if (!rafId) rafId = window.requestAnimationFrame(updateParallax);
    };

    if ('IntersectionObserver' in window) {
      const io = new IntersectionObserver(function (entries) {
        entries.forEach(function (entry) {
          if (!(entry.target instanceof HTMLElement)) return;
          if (entry.isIntersecting) visible.add(entry.target);
          else visible.delete(entry.target);
        });
        scheduleParallax();
      }, { rootMargin: '120px 0px' });

      parallaxEls.forEach(function (el) {
        if (el instanceof HTMLElement) io.observe(el);
      });
    } else {
      parallaxEls.forEach(function (el) {
        if (el instanceof HTMLElement) visible.add(el);
      });
    }

    window.addEventListener('scroll', scheduleParallax, { passive: true });
    window.addEventListener('resize', scheduleParallax, { passive: true });
    scheduleParallax();
  }

  // --- scroll reveals -----------------------------------------------------
  const revealEls = Array.from(document.querySelectorAll('.reveal')).filter(
    function (el) { return el instanceof HTMLElement; }
  );

  if (revealEls.length > 0 && !reducedMotion.matches && 'IntersectionObserver' in window) {
    document.documentElement.classList.add('js-reveal');
    const revealIo = new IntersectionObserver(function (entries) {
      entries.forEach(function (entry) {
        if (entry.isIntersecting) {
          entry.target.classList.add('is-in');
          revealIo.unobserve(entry.target);
        }
      });
    }, { threshold: 0.14, rootMargin: '0px 0px -40px 0px' });

    revealEls.forEach(function (el) { revealIo.observe(el); });
  }

  // --- feature stepper (used by legacy/vertical pages when present) -------
  const stepper = document.getElementById('stepper');

  if (stepper) {
    const steps = Array.from(stepper.querySelectorAll('.step'));
    const panes = Array.from(stepper.querySelectorAll('.pane'));
    const counter = stepper.querySelector('.pane-counter');

    const pad = function (/** @type {number} */ n) {
      return String(n).padStart(2, '0');
    };

    const show = function (/** @type {number} */ active) {
      steps.forEach(function (step, i) {
        step.classList.toggle('is-active', i === active);
        step.classList.toggle('is-done', i < active);
        const head = step.querySelector('.step-head');
        if (!head) return;
        if (i === active) head.setAttribute('aria-current', 'step');
        else head.removeAttribute('aria-current');
      });
      panes.forEach(function (pane, i) {
        pane.classList.toggle('is-active', i === active);
        pane.classList.toggle('is-before', i < active);
      });
      if (counter) counter.textContent = pad(active + 1) + ' / ' + pad(steps.length);
    };

    const reserve = function () {
      let tallest = 0;
      stepper.querySelectorAll('.step-body p').forEach(function (p) {
        if (p instanceof HTMLElement) tallest = Math.max(tallest, p.offsetHeight);
      });
      stepper.style.setProperty('--step-body-h', tallest + 'px');
    };

    steps.forEach(function (step, i) {
      const head = step.querySelector('.step-head');
      if (head) head.addEventListener('click', function () { show(i); });
    });

    reserve();
    window.addEventListener('resize', reserve);
    stepper.setAttribute('data-enhanced', 'true');
    show(0);
  }
})();
