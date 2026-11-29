! sphere_golem95.f90 -- Golem95's one-loop integrals for C, C++, Python and Julia: the Fortran half of Sphere's
! C interface to Golem95 1.3.4 and OneLOop 3.6.1 (the other half is sphere_golem95_guard.c, the header
! sphere_golem95.h).
!
! Golem95 has no C interface. Its LoopTools-like functions ga0i ... gf0i (and ga0iC, gb0iC, gc0iC, gd0c for complex
! masses) are external Fortran functions that take a LoopTools name, the kinematics and mu^2, and give one coefficient
! of the Laurent series in epsilon. These are their bind(C) twins, giving the three coefficients at once. They are
! compiled with Golem95's own sources into Sphere's library (bridge/snn/<side>/golem95), never into the machine's.
!
! OneLOop is configured before every integral as Sphere's Java engine configures it (on-shell threshold 100 epsilon,
! scale sqrt(mu^2)): Golem95 alone sets them at its first call, from whichever integral came first, so that a value
! would depend on what the program computed before. Golem95's messages (tab_erreur_par) are cleared before each
! integral, so that what is said after it -- its warnings, or why it stopped -- is about that integral only.

module sphere_golem95_f
  use, intrinsic :: iso_c_binding
  use precision_golem, only: ki, ki_avh
  implicit none
  private
  public :: sphere_golem95_f_real, sphere_golem95_f_complex, sphere_golem95_f_reset, sphere_golem95_f_stop

  integer, parameter :: nargs(6) = (/ 1, 3, 6, 10, 15, 21 /)
  real(ki), save :: mu2_before = 1._ki
  logical, save :: inside = .false.

contains

  !> Before an integral: OneLOop pinned, Golem95's messages and warning flag cleared, mu^2 kept to be put back.
  subroutine enter(mu2)
    use avh_olo, only: olo_onshell, olo_scale
    use parametre, only: olo, mu2_scale_par, not_enough_accuracy_par
    use sortie_erreur, only: tab_erreur_par
    real(ki), intent(in) :: mu2
    integer :: i
    mu2_before = mu2_scale_par
    call olo_onshell(real(100._ki * epsilon(1._ki), ki_avh))
    call olo_scale(real(sqrt(mu2), ki_avh))
    olo = .true.
    not_enough_accuracy_par = .false.
    do i = 1, size(tab_erreur_par)
      tab_erreur_par(i)%a_imprimer = .false.
    end do
    inside = .true.
  end subroutine enter

  !> What Golem95 said (its messages still to be printed, with their values), into a C string; the messages cleared.
  subroutine said(message, capacity)
    use sortie_erreur, only: tab_erreur_par
    character(kind=c_char), dimension(*), intent(inout) :: message
    integer(c_int), intent(in) :: capacity
    character(len=2048) :: text
    character(len=64) :: word
    integer :: i, j, p
    text = ''
    do i = 1, size(tab_erreur_par)
      if (.not. tab_erreur_par(i)%a_imprimer) cycle
      if (len_trim(text) > 0) then
        text = trim(text) // ': ' // trim(tab_erreur_par(i)%chaine)
      else
        text = trim(tab_erreur_par(i)%chaine)
      end if
      p = index(text, '%d0')
      if (p > 0) then
        write(word, '(i0)') tab_erreur_par(i)%arg_int
        text = text(1:p - 1) // trim(word) // text(p + 3:)
      end if
      p = index(text, '%f0')
      if (p > 0) then
        write(word, '(es23.15)') tab_erreur_par(i)%arg_real
        text = text(1:p - 1) // trim(adjustl(word)) // text(p + 3:)
      end if
      p = index(text, '%c0')
      if (p > 0) text = text(1:p - 1) // trim(tab_erreur_par(i)%arg_char) // text(p + 3:)
      tab_erreur_par(i)%a_imprimer = .false.
    end do
    j = max(0, min(len_trim(text), int(capacity) - 1))
    do i = 1, j
      message(i) = text(i:i)
    end do
    message(j + 1) = c_null_char
  end subroutine said

  !> After an integral: 1 when Golem95 warned (what it said in warning), else 0.
  integer(c_int) function leave(warning, capacity)
    use parametre, only: not_enough_accuracy_par
    character(kind=c_char), dimension(*), intent(inout) :: warning
    integer(c_int), intent(in) :: capacity
    inside = .false.
    leave = merge(1_c_int, 0_c_int, not_enough_accuracy_par)
    if (leave == 1) then
      call said(warning, capacity)
    else
      warning(1) = c_null_char
    end if
  end function leave

  function name_of(name, length) result(idt)
    character(kind=c_char), dimension(*), intent(in) :: name
    integer(c_int), intent(in) :: length
    character(len=length) :: idt
    integer :: i
    do i = 1, length
      idt(i:i) = name(i)
    end do
  end function name_of

  !> Real kinematics: n propagators (1 to 6), the LoopTools name (length characters, checked by the C side), the
  !> invariants and squared masses in LoopTools' order, mu^2. out: Re, Im of the 1/eps^2, 1/eps and finite parts;
  !> warning: what Golem95 warned of, when it did (the function then gives 1).
  integer(c_int) function sphere_golem95_f_real(n, name, length, args, mu2, out, warning, capacity) &
      bind(C, name="sphere_golem95_f_real")
    integer(c_int), value :: n, length, capacity
    character(kind=c_char), dimension(*), intent(in) :: name
    real(c_double), dimension(*), intent(in) :: args
    real(c_double), value :: mu2
    real(c_double), dimension(6), intent(out) :: out
    character(kind=c_char), dimension(*), intent(inout) :: warning
    complex(ki), external :: ga0i, gb0i, gc0i, gd0i, ge0i, gf0i
    real(ki) :: a(21), m
    complex(ki) :: z
    character(len=length) :: idt
    integer :: k
    a = 0._ki
    a(1:nargs(n)) = args(1:nargs(n))
    m = mu2
    idt = name_of(name, length)
    call enter(m)
    do k = -2, 0
      select case (n)
      case (1)
        z = ga0i(idt, a(1), m, k)
      case (2)
        z = gb0i(idt, a(1), a(2), a(3), m, k)
      case (3)
        z = gc0i(idt, a(1), a(2), a(3), a(4), a(5), a(6), m, k)
      case (4)
        z = gd0i(idt, a(1), a(2), a(3), a(4), a(5), a(6), a(7), a(8), a(9), a(10), m, k)
      case (5)
        z = ge0i(idt, a(1), a(2), a(3), a(4), a(5), a(6), a(7), a(8), a(9), a(10), a(11), a(12), a(13), a(14), a(15), m, k)
      case default
        z = gf0i(idt, a(1), a(2), a(3), a(4), a(5), a(6), a(7), a(8), a(9), a(10), a(11), a(12), a(13), a(14), a(15), &
                 a(16), a(17), a(18), a(19), a(20), a(21), m, k)
      end select
      out(2 * (k + 2) + 1) = real(z, c_double)
      out(2 * (k + 2) + 2) = real(aimag(z), c_double)
    end do
    sphere_golem95_f_real = leave(warning, capacity)
  end function sphere_golem95_f_real

  !> Complex kinematics (complex masses, as for a W or a top of finite width): A, B and C by name, D as its scalar
  !> integral (name dd0). args: Re, Im of each argument in turn.
  integer(c_int) function sphere_golem95_f_complex(n, name, length, args, mu2, out, warning, capacity) &
      bind(C, name="sphere_golem95_f_complex")
    integer(c_int), value :: n, length, capacity
    character(kind=c_char), dimension(*), intent(in) :: name
    real(c_double), dimension(*), intent(in) :: args
    real(c_double), value :: mu2
    real(c_double), dimension(6), intent(out) :: out
    character(kind=c_char), dimension(*), intent(inout) :: warning
    complex(ki), external :: ga0iC, gb0iC, gc0iC, gd0c
    complex(ki) :: a(10), z
    real(ki) :: m
    character(len=length) :: idt
    integer :: k, i
    a = (0._ki, 0._ki)
    do i = 1, nargs(n)
      a(i) = cmplx(args(2 * i - 1), args(2 * i), ki)
    end do
    m = mu2
    idt = name_of(name, length)
    call enter(m)
    do k = -2, 0
      select case (n)
      case (1)
        z = ga0iC(idt, a(1), m, k)
      case (2)
        z = gb0iC(idt, a(1), a(2), a(3), m, k)
      case (3)
        z = gc0iC(idt, a(1), a(2), a(3), a(4), a(5), a(6), m, k)
      case default
        z = gd0c(a(1), a(2), a(3), a(4), a(5), a(6), a(7), a(8), a(9), a(10), m, k)
      end select
      out(2 * (k + 2) + 1) = real(z, c_double)
      out(2 * (k + 2) + 2) = real(aimag(z), c_double)
    end do
    sphere_golem95_f_complex = leave(warning, capacity)
  end function sphere_golem95_f_complex

  !> For the library's own check of its guard: a Fortran STOP, as Golem95's on what it cannot compute.
  subroutine sphere_golem95_f_stop() bind(C, name="sphere_golem95_f_stop")
    stop 'the check of the STOP guard'
  end subroutine sphere_golem95_f_stop

  !> After Golem95 stopped in an integral (the C side caught its STOP): why, in message, and its state made clean
  !> again -- what initgolem95 allocated freed, mu^2 put back -- so that the next integral can be computed.
  subroutine sphere_golem95_f_reset(message, capacity) bind(C, name="sphere_golem95_f_reset")
    use matrice_s, only: exitgolem95
    use parametre, only: mu2_scale_par
    character(kind=c_char), dimension(*), intent(inout) :: message
    integer(c_int), value :: capacity
    call said(message, capacity)
    if (inside) then
      inside = .false.
      call exitgolem95()
    end if
    mu2_scale_par = mu2_before
  end subroutine sphere_golem95_f_reset

end module sphere_golem95_f
