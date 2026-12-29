<template>
  <svg class="truck-portrait" viewBox="0 0 200 114" aria-hidden="true">
    <ellipse cx="99" cy="98" rx="91" ry="10" fill="#050a0e" opacity=".6" />
    <g stroke="#101820" stroke-width="2" stroke-linejoin="round">
      <path fill="#252d33" d="M24 61 169 44l7 23-75 27-77-5z" />
      <path fill="currentColor" d="m17 19 49-8 30 6 6 9 84-8 7 8-19 27-76 21-29-30-52-14z" />
      <path fill="#fff" opacity=".32" stroke="none" d="m18 20 47-8 29 6-52 8z" />
      <path fill="#111d27" opacity=".3" d="m81 27 13-8 7 9 85-9 5 6-90 13z" />
      <path fill="#111d27" opacity=".24" stroke="none" d="m104 42 81-13-14 21-66 18z" />
      <path stroke="currentColor" stroke-width="4" d="m117 38-3 29m20-32-5 27m23-29-8 25m25-29-10 25" />
      <path fill="currentColor" d="m25 31 54-4 14 11v25l-21 8-52-10z" />
      <path fill="#223542" d="m28 35 37 2v21l-41-3zM71 37l14-3 3 19-17 5z" />
      <path stroke="#5d7e92" d="m30 39 32 2m12-1 8-2" />
      <path fill="currentColor" d="m15 56 54 5 29-8v17L67 90l-53-8z" />
      <path fill="#253039" d="m27 60 29 3v18l-29-4z" />
      <path stroke="#65717c" d="m30 64 23 3m-23 1 23 3m-23 1 23 3" />
      <path fill="#fff6d4" d="M16 63h8v6h-8zm43 4h8v6h-8z" />
      <path fill="#414e56" d="m12 77 57 7v10l-57-7z" />
      <path fill="currentColor" d="m10 19 64 6 20-7 1 8-19 8-66-7z" />
      <path stroke="#f7f4dc" stroke-width="1" d="M14 57V44l56 4v13M20 57V45m41 16V47" />
      <g v-for="[x, y, size] in [[162,67,15],[135,74,16],[88,86,19]]" :key="x">
        <ellipse :cx="x-5" :cy="y" :rx="size" :ry="size+1" fill="#10151b" />
        <ellipse :cx="x" :cy="y" :rx="size-3" :ry="size+1" fill="#252d34" stroke="#46515a" stroke-dasharray="3 2" />
        <ellipse :cx="x" :cy="y" :rx="size*.48" :ry="size*.61" fill="currentColor" />
        <ellipse :cx="x" :cy="y" :rx="size*.24" :ry="size*.32" fill="#3a4146" />
      </g>
    </g>
  </svg>
</template>
