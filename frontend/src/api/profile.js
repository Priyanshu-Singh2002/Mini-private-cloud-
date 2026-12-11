import client from './client'

export function getMyProfile() {
  return client.get('/users/me')
}

export function updateMyProfile(profile) {
  return client.patch('/users/me', profile)
}
