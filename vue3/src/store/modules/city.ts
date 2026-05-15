import { defineStore } from 'pinia'
import { getCurrentCity, getHotCity, getOtherCity } from '@/api/area'
import type { AreaItem } from '@/types/api'
import { isSuccessResponse } from '@/utils/response'

export interface CityState {
  currentCity: {
    id: number | string | null;
    name: string;
  };
  hotCities: AreaItem[];
  otherCities: AreaItem[];
  isLoaded: boolean;
}

export const useCityStore = defineStore('city', {
  state: (): CityState => ({
    currentCity: {
      id: null,
      name: '全国'
    },
    hotCities: [],
    otherCities: [],
    isLoaded: false
  }),
  // pinia-plugin-persistedstate v4 的字段名是 pick（v3 叫 paths），
  // 写成 paths 会让整个 defineStore 调用类型失配，连带 getters/actions 全部丢失推导。
  persist: {
    pick: ['currentCity']
  },
  getters: {
    selectedAreaId(state): number | null {
      const id = state.currentCity.id;
      if (id === null || id === 0 || id === '0' || id === 1 || id === '1') {
        return null;
      }
      return Number(id);
    }
  },
  actions: {
    setCity(city: { id: number | string | null; name: string }) {
      if (city.name === '全国' || city.id === 0 || city.id === 1 || city.id === null) {
        this.currentCity = { id: null, name: '全国' };
      } else {
        this.currentCity = { id: city.id, name: city.name };
      }
    },
    async initCity() {
      // 若已有选择城市（本地持久化），无需强制覆盖
      if (this.currentCity.id !== null && this.currentCity.name) {
        return;
      }
      try {
        const res = await getCurrentCity();
        if (isSuccessResponse(res) && res.data) {
          this.setCity({ id: res.data.id, name: res.data.name });
        }
      } catch {
        this.setCity({ id: null, name: '全国' });
      }
    },
    async fetchAllCityData() {
      if (this.isLoaded && this.hotCities.length > 0) return;
      try {
        const [hotRes, otherRes] = await Promise.all([getHotCity(), getOtherCity()]);
        if (isSuccessResponse(hotRes)) {
          this.hotCities = hotRes.data || [];
        }
        if (isSuccessResponse(otherRes)) {
          this.otherCities = otherRes.data || [];
        }
        this.isLoaded = true;
      } catch (err) {
        console.error('Failed to load city data:', err);
      }
    }
  }
});
